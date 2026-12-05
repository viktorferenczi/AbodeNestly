import type { ListItem, PantryItem, Recipe, RecipeIngredient, ShoppingList } from '@abodenestly/contract';
import { nameKey } from '../lib/nameKey.ts';
import { round3 } from '../lib/quantity.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

// PANT-12 / DESIGN D6 and D7, computed on the device from the local pantry (never GET /pantry/can-make), so it works offline.
// Same rule as the route (api/_lib/canMake.ts): an ingredient matches live pantry items by name key. Without a quantity it
// needs any stock above 0. With one, the stock in the same unit (ignoring case and spaces; no unit is a unit of its own)
// must cover it, adding up the recipe's repeated lines of that name and unit; if nothing is held in that unit the amounts
// cannot be compared before unit conversion, so any positive stock of the name counts.

const unitKey = (unit: string | null | undefined): string => (unit ?? '').trim().toLowerCase();

export type IngredientLine = { ingredient: RecipeIngredient; inStock: boolean };
export type RecipeRow = { recipe: Recipe; lines: IngredientLine[]; have: number; total: number; canMake: boolean };
export type RecipeFilter = 'all' | 'can-make';

const byName = (a: { name: string }, b: { name: string }) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });

/** The recipe's live ingredients with their stock status, in the order written. */
export function ingredientLines(ingredients: RecipeIngredient[], items: PantryItem[]): IngredientLine[] {
  const held = new Map<string, Array<{ unit: string; quantity: number }>>();
  for (const item of items) {
    if (item.deleted_at != null || !(item.quantity > 0)) continue;
    const key = nameKey(item.name);
    held.set(key, [...(held.get(key) ?? []), { unit: unitKey(item.unit), quantity: item.quantity }]);
  }
  const live = ingredients.filter((i) => i.deleted_at == null);
  // Repeated lines (sugar for the dough and for the glaze) need their amounts added up.
  const needed = new Map<string, number | null>();
  const groupOf = (i: RecipeIngredient) => `${nameKey(i.name)}\u0000${unitKey(i.unit)}`;
  for (const i of live) {
    const key = groupOf(i);
    const sum = needed.get(key) ?? null;
    needed.set(key, i.quantity == null ? sum : (sum ?? 0) + i.quantity);
  }
  return live.map((ingredient) => {
    const stock = held.get(nameKey(ingredient.name)) ?? [];
    const amount = needed.get(groupOf(ingredient)) ?? null;
    let inStock = stock.length > 0;
    if (inStock && amount !== null) {
      const same = stock.filter((s) => s.unit === unitKey(ingredient.unit));
      inStock = same.length === 0 || same.reduce((sum, s) => sum + s.quantity, 0) >= amount;
    }
    return { ingredient, inStock };
  });
}

/** One row per live recipe, by name. A recipe with no live ingredients is never makeable. */
export function recipeRows(recipes: Recipe[], ingredients: RecipeIngredient[], items: PantryItem[]): RecipeRow[] {
  const byRecipe = new Map<string, RecipeIngredient[]>();
  for (const i of ingredients) byRecipe.set(i.recipe_id, [...(byRecipe.get(i.recipe_id) ?? []), i]);
  return recipes
    .filter((r) => r.deleted_at == null)
    .sort(byName)
    .map((recipe) => {
      const lines = ingredientLines(byRecipe.get(recipe.id) ?? [], items);
      const have = lines.filter((l) => l.inStock).length;
      return { recipe, lines, have, total: lines.length, canMake: lines.length > 0 && have === lines.length };
    });
}

export const filterRecipes = (rows: RecipeRow[], filter: RecipeFilter): RecipeRow[] => (filter === 'can-make' ? rows.filter((r) => r.canMake) : rows);

/** "7 of 9 in stock". */
export const stockLabel = (row: Pick<RecipeRow, 'have' | 'total'>): string => `${row.have} of ${row.total} in stock`;

/** "2 kg flour", "3 eggs", or just "salt" when no amount is given. */
export function ingredientLabel(i: Pick<RecipeIngredient, 'name' | 'quantity' | 'unit'>): string {
  if (i.quantity == null) return i.name;
  const amount = `${round3(i.quantity)}${i.unit?.trim() ? ` ${i.unit.trim()}` : ''}`;
  return `${amount} ${i.name}`;
}

/** The list "Add missing" writes to: the oldest live list that is neither archived nor a template (D7). */
export function targetList(lists: ShoppingList[]): ShoppingList | null {
  const open = lists.filter((l) => l.deleted_at == null && l.archived_at == null && !l.is_template);
  return open.sort((a, b) => a.created_at.localeCompare(b.created_at) || a.id.localeCompare(b.id))[0] ?? null;
}

/** The missing lines that are not already an unchecked item on the list. */
export function missingToAdd(lines: IngredientLine[], listItems: ListItem[]): IngredientLine[] {
  const onList = new Set(listItems.filter((i) => i.deleted_at == null && !i.checked).map((i) => nameKey(i.name)));
  const seen = new Set<string>();
  return lines
    .filter((l) => !l.inStock)
    .filter((l) => {
      const key = nameKey(l.ingredient.name);
      if (onList.has(key) || seen.has(key)) return false;
      seen.add(key);
      return true;
    });
}

/** DESIGN D7 "Add missing to list": manual-style items with source `recipe`, through the outbox. Returns how many were added. */
export async function addMissingToList(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; listId: string; userId: string | null; lines: IngredientLine[] },
): Promise<number> {
  const uuid = deps.uuid ?? (() => crypto.randomUUID());
  const now = (deps.now ?? (() => new Date().toISOString()))();
  for (const { ingredient } of input.lines) {
    const row: ListItem = {
      id: uuid(),
      household_id: input.householdId,
      list_id: input.listId,
      name: ingredient.name.trim(),
      name_key: nameKey(ingredient.name),
      quantity: ingredient.quantity,
      unit: ingredient.unit,
      note: null,
      barcode: null,
      checked: false,
      checked_at: null,
      checked_by: null,
      manual_position: null,
      source: 'recipe',
      pantry_item_id: null,
      maint_task_id: null,
      created_by: input.userId,
      deleted_at: null,
      created_at: now,
      updated_at: now,
      sync_seq: 0,
    };
    await mutate(db, deps).upsert('list_item', row);
  }
  return input.lines.length;
}

// ---------- the edit form ----------

/** An ingredient as the form holds it: text, with `id` set when it already exists. */
export type IngredientDraft = { id?: string; name: string; quantity: string; unit: string };
export type RecipeDraft = { name: string; instructions: string; ingredients: IngredientDraft[] };
export type ParsedIngredient = { id?: string; name: string; quantity: number | null; unit: string | null };

/** Empty is no amount (null); otherwise a number above 0. */
export function parseIngredientQuantity(text: string): number | null | 'invalid' {
  const t = text.trim().replace(',', '.');
  if (t === '') return null;
  if (!/^\d*\.?\d+$/.test(t)) return 'invalid';
  const n = Number(t);
  return n > 0 ? round3(n) : 'invalid';
}

export type DraftProblem = { name?: 'empty'; ingredients: Array<{ name?: 'empty'; quantity?: 'invalid' }> };

/** A row left entirely blank is ignored; a row with an amount or unit needs a name. */
export function validateDraft(draft: RecipeDraft): { problem: DraftProblem | null; ingredients: ParsedIngredient[] } {
  const problem: DraftProblem = { ingredients: [] };
  const parsed: ParsedIngredient[] = [];
  let bad = false;
  if (!draft.name.trim()) {
    problem.name = 'empty';
    bad = true;
  }
  for (const row of draft.ingredients) {
    const blank = !row.name.trim() && !row.quantity.trim() && !row.unit.trim();
    if (blank && !row.id) {
      problem.ingredients.push({});
      continue;
    }
    const quantity = parseIngredientQuantity(row.quantity);
    const issue: DraftProblem['ingredients'][number] = {};
    if (!row.name.trim()) issue.name = 'empty';
    if (quantity === 'invalid') issue.quantity = 'invalid';
    problem.ingredients.push(issue);
    if (issue.name || issue.quantity) bad = true;
    else parsed.push({ id: row.id, name: row.name.trim(), quantity: quantity as number | null, unit: row.unit.trim() || null });
  }
  return { problem: bad ? problem : null, ingredients: parsed };
}

export const draftOf = (recipe: Recipe | null, ingredients: RecipeIngredient[]): RecipeDraft => ({
  name: recipe?.name ?? '',
  instructions: recipe?.instructions ?? '',
  ingredients: ingredients
    .filter((i) => i.deleted_at == null)
    .map((i) => ({ id: i.id, name: i.name, quantity: i.quantity == null ? '' : String(round3(i.quantity)), unit: i.unit ?? '' })),
});

/**
 * Creates the recipe (`before` null) or saves the changes of one: the recipe's changed columns, each ingredient's changed
 * columns, new ingredients, and a soft delete for every existing ingredient the form dropped. The recipe is queued first, so
 * its ingredients never reach the server before it. Returns the recipe id.
 */
export async function saveRecipe(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: {
    householdId: string;
    before: { recipe: Recipe; ingredients: RecipeIngredient[] } | null;
    name: string;
    instructions: string;
    ingredients: ParsedIngredient[];
  },
): Promise<string> {
  const uuid = deps.uuid ?? (() => crypto.randomUUID());
  const now = (deps.now ?? (() => new Date().toISOString()))();
  const name = input.name.trim();
  const instructions = input.instructions.trim() || null;
  const write = mutate(db, deps);
  const newIngredient = (recipeId: string, i: ParsedIngredient): RecipeIngredient => ({
    id: uuid(),
    household_id: input.householdId,
    recipe_id: recipeId,
    name: i.name,
    name_key: nameKey(i.name),
    quantity: i.quantity,
    unit: i.unit,
    deleted_at: null,
    created_at: now,
    updated_at: now,
    sync_seq: 0,
  });

  if (!input.before) {
    const id = uuid();
    const recipe: Recipe = { id, household_id: input.householdId, name, instructions, deleted_at: null, created_at: now, updated_at: now, sync_seq: 0 };
    await write.upsert('recipe', recipe);
    for (const i of input.ingredients) await write.upsert('recipe_ingredient', newIngredient(id, i));
    return id;
  }

  const { recipe, ingredients: existing } = input.before;
  const changed: Record<string, unknown> = {};
  if (name !== recipe.name) changed.name = name;
  if (instructions !== recipe.instructions) changed.instructions = instructions;
  if (Object.keys(changed).length > 0) await write.patch('recipe', recipe.id, changed);

  const kept = new Set<string>();
  for (const i of input.ingredients) {
    const before = i.id ? existing.find((e) => e.id === i.id && e.deleted_at == null) : undefined;
    if (!before) {
      await write.upsert('recipe_ingredient', newIngredient(recipe.id, i));
      continue;
    }
    kept.add(before.id);
    const fields: Record<string, unknown> = {};
    if (i.name !== before.name) fields.name = i.name;
    if (i.quantity !== before.quantity) fields.quantity = i.quantity;
    if (i.unit !== before.unit) fields.unit = i.unit;
    // The server derives name_key from name; keep the local copy in step until the next pull.
    if (Object.keys(fields).length > 0) await write.patch('recipe_ingredient', before.id, fields, fields.name ? { name_key: nameKey(i.name) } : {});
  }
  for (const e of existing) if (e.deleted_at == null && !kept.has(e.id)) await write.remove('recipe_ingredient', e.id);
  return recipe.id;
}

/** Soft delete of the recipe; its ingredients stay and go with it. */
export const deleteRecipe = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string) => mutate(db, deps).remove('recipe', id);
