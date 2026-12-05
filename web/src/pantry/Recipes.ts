import type { PantryItem, UnitConversion } from '@abodenestly/contract';
import { nameKey } from '../lib/nameKey.ts';
import { parseQuantity, round3 } from '../lib/quantity.ts';
import type { HouseholdDb, RecipeIngredientRow, RecipeRow } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';
import { convertedFigures, unitKey } from './Units.ts';

/** One ingredient against the pantry. `shortfall` is what is still needed in the ingredient's own unit, or null when it has no amount. */
export type IngredientMatch = { ingredient: RecipeIngredientRow; inStock: boolean; shortfall: number | null };
export type RecipeMatch = { recipe: RecipeRow; ingredients: IngredientMatch[]; inStock: number; total: number; canMake: boolean };

const live = <T extends { deleted_at: string | null }>(rows: readonly T[]) => rows.filter((r) => r.deleted_at == null);

/** How much of `unit` the live items named `key` hold; null when none of them is comparable (other unit, no conversion). */
function stockOf(items: readonly PantryItem[], key: string, unit: string | null, conversions: readonly UnitConversion[]): number | null {
  let total = 0;
  let comparable = false;
  for (const item of items) {
    if (nameKey(item.name) !== key) continue;
    if (unit == null || item.unit == null || unitKey(item.unit) === unitKey(unit)) {
      total += item.quantity;
      comparable = true;
      continue;
    }
    const figure = convertedFigures(item.quantity, item.unit, conversions).find((f) => unitKey(f.unit) === unitKey(unit));
    if (figure) {
      total += figure.quantity;
      comparable = true;
    }
  }
  return comparable ? round3(total) : null;
}

/**
 * PANT-12 AC1/AC2/AC6: matches a recipe's live ingredients against the local pantry quantities, so it works offline.
 * An ingredient without an amount is in stock when any live item of that name has quantity above zero. With an amount it needs at least that much,
 * counting other units through the household's conversions; a unit that cannot be compared counts as missing.
 */
export function matchRecipe(
  recipe: RecipeRow,
  ingredients: readonly RecipeIngredientRow[],
  items: readonly PantryItem[],
  conversions: readonly UnitConversion[] = [],
): RecipeMatch {
  const liveItems = live(items);
  const lines = live(ingredients)
    .filter((i) => i.recipe_id === recipe.id)
    .map((ingredient): IngredientMatch => {
      const have = stockOf(liveItems, nameKey(ingredient.name), ingredient.unit, conversions);
      if (ingredient.quantity == null) return { ingredient, inStock: (have ?? 0) > 0, shortfall: null };
      const missing = round3(ingredient.quantity - (have ?? 0));
      return { ingredient, inStock: missing <= 0, shortfall: missing > 0 ? missing : 0 };
    });
  const inStock = lines.filter((l) => l.inStock).length;
  return { recipe, ingredients: lines, inStock, total: lines.length, canMake: lines.length > 0 && inStock === lines.length };
}

/** D6: live recipes by name with their match; `canMakeOnly` is the "Can make" segment. */
export function recipeRows(
  recipes: readonly RecipeRow[],
  ingredients: readonly RecipeIngredientRow[],
  items: readonly PantryItem[],
  conversions: readonly UnitConversion[],
  canMakeOnly = false,
): RecipeMatch[] {
  return live(recipes)
    .sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }))
    .map((r) => matchRecipe(r, ingredients, items, conversions))
    .filter((m) => !canMakeOnly || m.canMake);
}

export const progressLabel = (m: Pick<RecipeMatch, 'inStock' | 'total'>) => `${m.inStock} of ${m.total} in stock`;

/** "2 kg flour", "3 eggs" (no unit), "salt". The first number is the amount; one word after it is the unit when more words follow. */
export function parseIngredientLine(line: string): { name: string; quantity: number | null; unit: string | null } | null {
  const text = line.trim().replace(/\s+/g, ' ');
  if (!text) return null;
  const parts = text.split(' ');
  const qty = parseQuantity(parts[0]!);
  if (qty.ok && qty.value != null && qty.value > 0 && parts.length > 1) {
    const rest = parts.slice(1);
    if (rest.length > 1) return { quantity: qty.value, unit: rest[0]!, name: rest.slice(1).join(' ') };
    return { quantity: qty.value, unit: null, name: rest[0]! };
  }
  return { name: text, quantity: null, unit: null };
}

export function ingredientLine(i: Pick<RecipeIngredientRow, 'name' | 'quantity' | 'unit'>): string {
  if (i.quantity == null) return i.name;
  return [String(round3(i.quantity)), i.unit, i.name].filter(Boolean).join(' ');
}

const sameLine = (a: { name: string; quantity: number | null; unit: string | null }, b: { name: string; quantity: number | null; unit: string | null }) =>
  nameKey(a.name) === nameKey(b.name) && a.quantity === b.quantity && (a.unit ?? null) === (b.unit ?? null);

type Input = { name: string; instructions: string; lines: string };

/** A new recipe with its ingredient lines. Returns null for a blank name. */
export async function createRecipe(db: HouseholdDb, deps: Partial<MutateDeps>, householdId: string, input: Input): Promise<string | null> {
  const name = input.name.trim();
  if (!name) return null;
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const row = { id, household_id: householdId, name, instructions: input.instructions.trim() || null, deleted_at: null };
  await mutate(db, deps).upsert('recipe', row as never);
  await writeIngredients(db, deps, householdId, id, [], input.lines);
  return id;
}

/** Writes only what changed: the name and instructions, then the ingredient lines that were added or dropped. */
export async function updateRecipe(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  recipe: RecipeRow,
  existing: readonly RecipeIngredientRow[],
  input: Input,
): Promise<boolean> {
  const name = input.name.trim();
  if (!name) return false;
  const changed: Record<string, unknown> = {};
  if (name !== recipe.name) changed.name = name;
  const instructions = input.instructions.trim() || null;
  if (instructions !== (recipe.instructions ?? null)) changed.instructions = instructions;
  if (Object.keys(changed).length > 0) await mutate(db, deps).patch('recipe', recipe.id, changed);
  await writeIngredients(db, deps, recipe.household_id, recipe.id, live(existing).filter((i) => i.recipe_id === recipe.id), input.lines);
  return true;
}

async function writeIngredients(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  householdId: string,
  recipeId: string,
  existing: readonly RecipeIngredientRow[],
  lines: string,
): Promise<void> {
  const wanted = lines.split('\n').map(parseIngredientLine).filter((l): l is NonNullable<typeof l> => l != null);
  const keep = new Set<string>();
  const fresh = wanted.filter((w) => {
    const hit = existing.find((e) => !keep.has(e.id) && sameLine(e, w));
    if (hit) keep.add(hit.id);
    return !hit;
  });
  for (const e of existing) if (!keep.has(e.id)) await mutate(db, deps).remove('recipe_ingredient', e.id);
  for (const w of fresh) {
    const id = (deps.uuid ?? (() => crypto.randomUUID()))();
    const row: RecipeIngredientRow = { id, household_id: householdId, recipe_id: recipeId, name: w.name, name_key: nameKey(w.name), quantity: w.quantity, unit: w.unit, deleted_at: null };
    await mutate(db, deps).upsert('recipe_ingredient', row as never);
  }
}

/**
 * D7 "Add missing to list" (SHOP-11 rule, not an X rule): one manual list item per missing ingredient, with the shortfall as the amount.
 * Returns how many were added. Goes through the same outbox as a quick add.
 */
export async function addMissingToList(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; listId: string; userId: string | null; match: RecipeMatch },
): Promise<number> {
  const now = (deps.now ?? (() => new Date().toISOString()))();
  let n = 0;
  for (const line of input.match.ingredients) {
    if (line.inStock) continue;
    const id = (deps.uuid ?? (() => crypto.randomUUID()))();
    const quantity = line.shortfall != null && line.shortfall > 0 ? line.shortfall : line.ingredient.quantity;
    await mutate(db, deps).upsert('list_item', {
      id,
      household_id: input.householdId,
      list_id: input.listId,
      name: line.ingredient.name,
      name_key: nameKey(line.ingredient.name),
      quantity,
      unit: line.ingredient.unit,
      note: null,
      barcode: null,
      checked: false,
      checked_at: null,
      checked_by: null,
      manual_position: null,
      source: 'manual',
      pantry_item_id: null,
      maint_task_id: null,
      created_by: input.userId,
      deleted_at: null,
      created_at: now,
      updated_at: now,
      sync_seq: 0,
    } as never);
    n++;
  }
  return n;
}
