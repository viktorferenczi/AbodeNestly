import type { Recipe } from '@abodenestly/contract';
import type { Queryable } from './queryable.ts';
import { ApiError } from './errors.ts';

// PANT-12 (SPEC §4, §7): the recipes whose ingredients are all in the pantry.
// An ingredient matches the household's live pantry items by `name_key`. Without a quantity it needs something in
// stock. With one, the stock in the same unit (compared ignoring case and spaces, a missing unit being its own unit)
// must cover it; if nothing is held in that unit the amounts cannot be compared without a conversion (PANT-13), so any
// positive stock of that name counts. A recipe with no live ingredients cannot be made.
type RecipeRow = Recipe;
export type CanMakeIngredient = { recipe_id: string; name_key: string; quantity: string | number | null; unit: string | null };
export type CanMakeStock = { name_key: string; unit_key: string; quantity: string | number };

const unitKey = (unit: string | null): string => (unit ?? '').trim().toLowerCase();

// Pure, so a fixed fixture gives a fixed answer.
export function recipesInStock(recipes: RecipeRow[], ingredients: CanMakeIngredient[], stock: CanMakeStock[]): RecipeRow[] {
  const byName = new Map<string, Array<{ unit_key: string; quantity: number }>>();
  for (const s of stock) {
    const quantity = Number(s.quantity);
    if (!(quantity > 0)) continue;
    const list = byName.get(s.name_key) ?? [];
    list.push({ unit_key: s.unit_key, quantity });
    byName.set(s.name_key, list);
  }
  const inStock = (i: CanMakeIngredient): boolean => {
    const held = byName.get(i.name_key) ?? [];
    if (held.length === 0) return false;
    if (i.quantity === null) return true;
    const needed = Number(i.quantity);
    const sameUnit = held.filter((h) => h.unit_key === unitKey(i.unit));
    if (sameUnit.length === 0) return true;
    return sameUnit.reduce((sum, h) => sum + h.quantity, 0) >= needed;
  };
  const needs = new Map<string, CanMakeIngredient[]>();
  for (const i of ingredients) needs.set(i.recipe_id, [...(needs.get(i.recipe_id) ?? []), i]);
  return recipes
    .filter((r) => {
      const list = needs.get(r.id) ?? [];
      return list.length > 0 && list.every(inStock);
    })
    .sort((a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase()) || a.id.localeCompare(b.id));
}

// Runs inside withUser, so RLS limits every row to households the caller belongs to.
export async function loadCanMake(client: Queryable, householdId: string): Promise<Recipe[]> {
  // RLS hides a household the caller does not belong to, so no row means "not yours" (or gone): 403, never an empty list.
  const flag = await client.query('select module_pantry as enabled from household where id = $1 and deleted_at is null', [
    householdId,
  ]);
  if (!flag.rows[0]) throw new ApiError(403, 'forbidden', 'Not a member of this household');
  if (!flag.rows[0].enabled) throw new ApiError(403, 'module_disabled', 'The pantry module is off');

  const recipes = await client.query(
    `select id, household_id, name, instructions, created_at, updated_at, deleted_at, sync_seq
       from recipe where household_id = $1 and deleted_at is null`,
    [householdId],
  );
  const ingredients = await client.query(
    `select ri.recipe_id, ri.name_key, ri.quantity, ri.unit
       from recipe_ingredient ri
       join recipe r on r.id = ri.recipe_id and r.household_id = ri.household_id and r.deleted_at is null
      where ri.household_id = $1 and ri.deleted_at is null`,
    [householdId],
  );
  const stock = await client.query(
    `select name_key, lower(btrim(coalesce(unit, ''))) as unit_key, sum(quantity) as quantity
       from pantry_item
      where household_id = $1 and deleted_at is null and quantity > 0
      group by name_key, lower(btrim(coalesce(unit, '')))`,
    [householdId],
  );
  return recipesInStock(recipes.rows as RecipeRow[], ingredients.rows as CanMakeIngredient[], stock.rows as CanMakeStock[]);
}
