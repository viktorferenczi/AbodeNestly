import type { ListItem, PantryItem, Recipe, RecipeIngredient, ShoppingList } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import {
  addMissingToList,
  deleteRecipe,
  draftOf,
  filterRecipes,
  ingredientLabel,
  ingredientLines,
  missingToAdd,
  parseIngredientQuantity,
  recipeRows,
  saveRecipe,
  stockLabel,
  targetList,
  validateDraft,
} from './Recipes.ts';

const pantry = (name: string, quantity: number, unit: string | null = null, over: Partial<PantryItem> = {}) =>
  ({ id: `p-${name}-${unit}`, household_id: 'h1', name, name_key: name.toLowerCase(), quantity, unit, deleted_at: null, ...over }) as PantryItem;
const ing = (id: string, recipe_id: string, name: string, quantity: number | null = null, unit: string | null = null, over: Partial<RecipeIngredient> = {}) =>
  ({ id, household_id: 'h1', recipe_id, name, name_key: name.toLowerCase(), quantity, unit, deleted_at: null, ...over }) as RecipeIngredient;
const rec = (id: string, name: string, over: Partial<Recipe> = {}) =>
  ({ id, household_id: 'h1', name, instructions: null, deleted_at: null, created_at: '2026-11-01T00:00:00Z', updated_at: '2026-11-01T00:00:00Z', sync_seq: 0, ...over }) as Recipe;
const deps = () => {
  let n = 0;
  return { uuid: () => `id${++n}`, now: () => '2026-12-05T10:00:00.000Z' };
};

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-12: in-stock rule (same as GET /pantry/can-make)', () => {
  it('AC2 an ingredient without an amount needs any positive stock of the name, ignoring case and spaces', () => {
    const lines = ingredientLines([ing('1', 'r', 'Salt'), ing('2', 'r', 'Pepper')], [pantry('salt ', 1), pantry('Pepper', 0)]);
    expect(lines.map((l) => l.inStock)).toEqual([true, false]);
  });
  it('with an amount the stock in the same unit must cover it', () => {
    const items = [pantry('Flour', 500, 'g')];
    expect(ingredientLines([ing('1', 'r', 'Flour', 500, 'G')], items)[0]!.inStock).toBe(true);
    expect(ingredientLines([ing('1', 'r', 'Flour', 600, 'g')], items)[0]!.inStock).toBe(false);
  });
  it('stock of the same name and unit is summed, and repeated ingredient lines are summed too', () => {
    const items = [pantry('Sugar', 100, 'g'), pantry('sugar', 150, 'g', { id: 'second' })];
    expect(ingredientLines([ing('1', 'r', 'Sugar', 200, 'g')], items)[0]!.inStock).toBe(true);
    const lines = ingredientLines([ing('1', 'r', 'Sugar', 150, 'g'), ing('2', 'r', 'Sugar', 150, 'g')], [pantry('Sugar', 250, 'g')]);
    expect(lines.map((l) => l.inStock)).toEqual([false, false]);
  });
  it('with no stock in that unit, any positive stock of the name counts', () => {
    expect(ingredientLines([ing('1', 'r', 'Milk', 2, 'cup')], [pantry('Milk', 1, 'l')])[0]!.inStock).toBe(true);
    expect(ingredientLines([ing('1', 'r', 'Eggs', 3)], [pantry('Eggs', 6, 'pcs')])[0]!.inStock).toBe(true);
  });
  it('a deleted pantry item or ingredient does not count', () => {
    const lines = ingredientLines([ing('1', 'r', 'Rice'), ing('2', 'r', 'Gone', null, null, { deleted_at: '2026-11-02T00:00:00Z' })], [
      pantry('Rice', 1, null, { deleted_at: '2026-11-02T00:00:00Z' }),
    ]);
    expect(lines.map((l) => [l.ingredient.name, l.inStock])).toEqual([['Rice', false]]);
  });
});

describe('PANT-12: recipe rows and filter', () => {
  const recipes = [rec('b', 'bread'), rec('a', 'Apple pie'), rec('e', 'Empty'), rec('d', 'Dead', { deleted_at: '2026-11-02T00:00:00Z' })];
  const ingredients = [ing('1', 'a', 'Apple'), ing('2', 'a', 'Flour'), ing('3', 'b', 'Flour'), ing('4', 'b', 'Yeast')];
  const items = [pantry('Apple', 3), pantry('Flour', 1), pantry('Yeast', 1)];

  it('AC1 sorts by name, hides deleted recipes and counts stocked ingredients', () => {
    const rows = recipeRows(recipes, ingredients, items);
    expect(rows.map((r) => [r.recipe.name, r.have, r.total, r.canMake])).toEqual([
      ['Apple pie', 2, 2, true],
      ['bread', 2, 2, true],
      ['Empty', 0, 0, false],
    ]);
  });
  it('a recipe with no ingredients is never makeable and Can make shows only the makeable ones', () => {
    const rows = recipeRows(recipes, ingredients, [pantry('Apple', 1)]);
    expect(filterRecipes(rows, 'can-make')).toEqual([]);
    expect(filterRecipes(rows, 'all')).toHaveLength(3);
    expect(filterRecipes(recipeRows(recipes, ingredients, items), 'can-make').map((r) => r.recipe.name)).toEqual(['Apple pie', 'bread']);
  });
  it('AC6 the label reads "7 of 9 in stock"', () => {
    expect(stockLabel({ have: 7, total: 9 })).toBe('7 of 9 in stock');
  });
  it('labels an ingredient with amount and unit, or just the name', () => {
    expect(ingredientLabel(ing('1', 'r', 'flour', 2, 'kg'))).toBe('2 kg flour');
    expect(ingredientLabel(ing('1', 'r', 'eggs', 3))).toBe('3 eggs');
    expect(ingredientLabel(ing('1', 'r', 'salt'))).toBe('salt');
  });
});

describe('PANT-12: add missing to the list', () => {
  const list = (id: string, created_at: string, over: Partial<ShoppingList> = {}) =>
    ({ id, household_id: 'h1', name: id, created_at, archived_at: null, is_template: false, deleted_at: null, ...over }) as ShoppingList;
  const onList = (name: string, over: Partial<ListItem> = {}) => ({ id: `l-${name}`, name, checked: false, deleted_at: null, ...over }) as ListItem;

  it('targets the oldest live list that is not archived or a template', () => {
    const lists = [
      list('new', '2026-11-03'),
      list('tpl', '2026-10-01', { is_template: true }),
      list('old-archived', '2026-10-02', { archived_at: '2026-11-01' }),
      list('dead', '2026-10-03', { deleted_at: '2026-11-01' }),
      list('old', '2026-11-01'),
    ];
    expect(targetList(lists)?.id).toBe('old');
    expect(targetList([])).toBeNull();
  });
  it('skips what is already unchecked on the list, and repeated names', () => {
    const lines = ingredientLines([ing('1', 'r', 'Milk'), ing('2', 'r', 'Eggs'), ing('3', 'r', 'Butter'), ing('4', 'r', 'butter')], []);
    const add = missingToAdd(lines, [onList('milk'), onList('Eggs', { checked: true })]);
    expect(add.map((l) => l.ingredient.name)).toEqual(['Eggs', 'Butter']);
  });
  it('AC3 writes list items with source recipe through the outbox', async () => {
    const db = await openHouseholdDb('h1');
    const lines = ingredientLines([ing('1', 'r', 'Flour', 500, 'g')], []);
    const n = await addMissingToList(db, deps(), { householdId: 'h1', listId: 'L', userId: 'u1', lines });
    expect(n).toBe(1);
    const rows = await db.list_item.toArray();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ list_id: 'L', name: 'Flour', name_key: 'flour', quantity: 500, unit: 'g', source: 'recipe', checked: false, created_by: 'u1' });
    const out = await db.outbox.toArray();
    expect(out.map((o) => [o.table, o.op])).toEqual([['list_item', 'upsert']]);
    await db.close();
  });
});

describe('PANT-12: the edit form', () => {
  it('parseIngredientQuantity: empty is none, a number above 0 is kept, the rest is invalid', () => {
    expect(parseIngredientQuantity('')).toBeNull();
    expect(parseIngredientQuantity(' 2,5 ')).toBe(2.5);
    for (const bad of ['0', '-1', 'abc', '1e3', '1.2.3']) expect(parseIngredientQuantity(bad)).toBe('invalid');
  });
  it('validateDraft needs a name, ignores blank new rows and flags a row with an amount but no name', () => {
    const ok = validateDraft({ name: 'Soup', instructions: '', ingredients: [{ name: 'Leek', quantity: '2', unit: ' pcs ' }, { name: '', quantity: '', unit: '' }] });
    expect(ok.problem).toBeNull();
    expect(ok.ingredients).toEqual([{ id: undefined, name: 'Leek', quantity: 2, unit: 'pcs' }]);
    const bad = validateDraft({ name: ' ', instructions: '', ingredients: [{ name: '', quantity: '3', unit: '' }, { name: 'X', quantity: 'zz', unit: '' }] });
    expect(bad.problem).toEqual({ name: 'empty', ingredients: [{ name: 'empty' }, { quantity: 'invalid' }] });
  });
  it('draftOf turns a recipe into form text and skips deleted ingredients', () => {
    const d = draftOf(rec('r', 'Soup', { instructions: 'Boil' }), [ing('1', 'r', 'Leek', 2, 'pcs'), ing('2', 'r', 'Old', null, null, { deleted_at: 'x' })]);
    expect(d).toEqual({ name: 'Soup', instructions: 'Boil', ingredients: [{ id: '1', name: 'Leek', quantity: '2', unit: 'pcs' }] });
  });

  it('saveRecipe creates the recipe before its ingredients in the outbox', async () => {
    const db = await openHouseholdDb('h1');
    const id = await saveRecipe(db, deps(), {
      householdId: 'h1',
      before: null,
      name: ' Soup ',
      instructions: ' Boil ',
      ingredients: [{ name: 'Leek', quantity: 2, unit: 'pcs' }, { name: 'Salt', quantity: null, unit: null }],
    });
    expect(await db.recipe.get(id)).toMatchObject({ name: 'Soup', instructions: 'Boil' });
    expect(await db.recipe_ingredient.count()).toBe(2);
    expect((await db.outbox.toArray()).map((o) => o.table)).toEqual(['recipe', 'recipe_ingredient', 'recipe_ingredient']);
    await db.close();
  });

  it('saveRecipe on an existing recipe patches changes, adds new ingredients and soft-deletes dropped ones', async () => {
    const db = await openHouseholdDb('h1');
    const recipe = rec('r', 'Soup');
    const keep = ing('1', 'r', 'Leek', 2, 'pcs');
    const drop = ing('2', 'r', 'Old');
    await db.recipe.put(recipe);
    await db.recipe_ingredient.bulkPut([keep, drop]);
    await saveRecipe(db, deps(), {
      householdId: 'h1',
      before: { recipe, ingredients: [keep, drop] },
      name: 'Leek soup',
      instructions: '',
      ingredients: [{ id: '1', name: 'Leek', quantity: 3, unit: 'pcs' }, { name: 'Cream', quantity: null, unit: null }],
    });
    expect((await db.recipe.get('r'))!.name).toBe('Leek soup');
    expect((await db.recipe_ingredient.get('1'))!.quantity).toBe(3);
    expect((await db.recipe_ingredient.get('2'))!.deleted_at).not.toBeNull();
    expect((await db.recipe_ingredient.toArray()).filter((i) => i.name === 'Cream')).toHaveLength(1);
    const ops = (await db.outbox.toArray()).map((o) => `${o.table}:${o.op}`);
    expect(ops).toEqual(['recipe:upsert', 'recipe_ingredient:upsert', 'recipe_ingredient:upsert', 'recipe_ingredient:delete']);
    await db.close();
  });

  it('deleteRecipe soft deletes through the outbox', async () => {
    const db = await openHouseholdDb('h1');
    await db.recipe.put(rec('r', 'Soup'));
    await deleteRecipe(db, deps(), 'r');
    expect((await db.recipe.get('r'))!.deleted_at).not.toBeNull();
    expect((await db.outbox.toArray()).map((o) => `${o.table}:${o.op}`)).toEqual(['recipe:delete']);
    await db.close();
  });
});
