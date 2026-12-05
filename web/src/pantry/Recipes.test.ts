import type { PantryItem, UnitConversion } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb, type RecipeIngredientRow, type RecipeRow } from '../sync/db.ts';
import { addMissingToList, createRecipe, ingredientLine, matchRecipe, parseIngredientLine, progressLabel, recipeRows, updateRecipe } from './Recipes.ts';

const recipe = (id = 'r1', name = 'Pancakes'): RecipeRow => ({ id, household_id: 'h1', name, instructions: null, deleted_at: null });
const ing = (id: string, name: string, quantity: number | null, unit: string | null = null, recipe_id = 'r1'): RecipeIngredientRow => ({
  id,
  household_id: 'h1',
  recipe_id,
  name,
  quantity,
  unit,
  deleted_at: null,
});
const item = (name: string, quantity: number, unit: string | null = null, over: Partial<PantryItem> = {}) =>
  ({ id: `p-${name}`, household_id: 'h1', name, quantity, unit, deleted_at: null, ...over }) as PantryItem;
const KG_G: UnitConversion = { household_id: 'h1', from_unit: 'kg', to_unit: 'g', factor: 1000 };

let n = 0;
const deps = () => ({ uuid: () => `m${++n}`, now: () => '2026-02-01T00:00:00Z' });
beforeEach(async () => {
  n = 0;
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-12: matching', () => {
  it('AC1: every ingredient in stock makes the recipe can-make', () => {
    const m = matchRecipe(recipe(), [ing('i1', 'Flour', 500, 'g'), ing('i2', 'Eggs', 2)], [item('flour', 800, 'g'), item('Eggs', 6)]);
    expect(m.canMake).toBe(true);
    expect(progressLabel(m)).toBe('2 of 2 in stock');
  });

  it('AC2: one missing ingredient excludes it from Can make and is flagged', () => {
    const rows = recipeRows([recipe()], [ing('i1', 'Flour', 500, 'g'), ing('i2', 'Milk', 1, 'l')], [item('Flour', 800, 'g')], [], true);
    expect(rows).toEqual([]);
    const m = matchRecipe(recipe(), [ing('i1', 'Flour', 500, 'g'), ing('i2', 'Milk', 1, 'l')], [item('Flour', 800, 'g')]);
    expect(m.ingredients.map((l) => [l.ingredient.name, l.inStock])).toEqual([['Flour', true], ['Milk', false]]);
    expect(m.ingredients[1]!.shortfall).toBe(1);
  });

  it('AC6: the match uses local quantities, conversions and ignores deleted rows', () => {
    const base = [ing('i1', 'Flour', 500, 'g')];
    expect(matchRecipe(recipe(), base, [item('Flour', 1, 'kg')], [KG_G]).canMake).toBe(true);
    expect(matchRecipe(recipe(), base, [item('Flour', 1, 'kg')], []).canMake).toBe(false);
    expect(matchRecipe(recipe(), base, [item('Flour', 900, 'g', { deleted_at: 'x' })]).canMake).toBe(false);
    expect(matchRecipe(recipe(), base, [item('Flour', 300, 'g')]).ingredients[0]!.shortfall).toBe(200);
  });

  it('an ingredient without an amount needs any stock above zero; a recipe with no ingredients is not can-make', () => {
    expect(matchRecipe(recipe(), [ing('i1', 'Salt', null)], [item('Salt', 0)]).canMake).toBe(false);
    expect(matchRecipe(recipe(), [ing('i1', 'Salt', null)], [item('Salt', 1)]).canMake).toBe(true);
    expect(matchRecipe(recipe(), [], []).canMake).toBe(false);
  });

  it('lists live recipes by name', () => {
    const rows = recipeRows([recipe('b', 'Bread'), recipe('a', 'Apple pie'), { ...recipe('c', 'Gone'), deleted_at: 'x' }], [], [], []);
    expect(rows.map((r) => r.recipe.name)).toEqual(['Apple pie', 'Bread']);
  });
});

describe('PANT-12: ingredient lines', () => {
  it('parses amount, unit and name', () => {
    expect(parseIngredientLine('2 kg flour')).toEqual({ quantity: 2, unit: 'kg', name: 'flour' });
    expect(parseIngredientLine('3 eggs')).toEqual({ quantity: 3, unit: null, name: 'eggs' });
    expect(parseIngredientLine('  salt ')).toEqual({ quantity: null, unit: null, name: 'salt' });
    expect(parseIngredientLine('   ')).toBeNull();
  });

  it('round-trips through ingredientLine', () => {
    expect(ingredientLine({ name: 'flour', quantity: 2, unit: 'kg' })).toBe('2 kg flour');
    expect(ingredientLine({ name: 'salt', quantity: null, unit: null })).toBe('salt');
  });
});

describe('PANT-12: writes', () => {
  it('creates a recipe and its ingredients, one outbox entry each', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createRecipe(db, deps(), 'h1', { name: ' Pancakes ', instructions: '', lines: '2 kg flour\n\nsalt' });
    expect(await db.recipe.get(id!)).toMatchObject({ name: 'Pancakes', instructions: null });
    expect(await db.recipe_ingredient.count()).toBe(2);
    expect((await db.outbox.toArray()).map((o) => o.table)).toEqual(['recipe', 'recipe_ingredient', 'recipe_ingredient']);
    expect(await createRecipe(db, deps(), 'h1', { name: '  ', instructions: '', lines: '' })).toBeNull();
    await db.close();
  });

  it('an edit writes only the changed name and the added or dropped lines', async () => {
    const db = await openHouseholdDb('h1');
    const id = (await createRecipe(db, deps(), 'h1', { name: 'Pancakes', instructions: '', lines: '2 kg flour\nsalt' }))!;
    await db.outbox.clear();
    const row = (await db.recipe.get(id))!;
    const existing = await db.recipe_ingredient.toArray();
    await updateRecipe(db, deps(), row, existing, { name: 'Pancakes', instructions: '', lines: '2 kg flour\n3 eggs' });
    const out = (await db.outbox.toArray()).map((o) => `${o.table}:${o.op}`);
    expect(out).toEqual(['recipe_ingredient:delete', 'recipe_ingredient:upsert']);
    await db.close();
  });

  it('AC3: Add missing queues one manual list item per missing ingredient, with the shortfall', async () => {
    const db = await openHouseholdDb('h1');
    const m = matchRecipe(recipe(), [ing('i1', 'Flour', 500, 'g'), ing('i2', 'Milk', 1, 'l'), ing('i3', 'Eggs', 2)], [item('Flour', 300, 'g'), item('Eggs', 2)]);
    const added = await addMissingToList(db, deps(), { householdId: 'h1', listId: 'l1', userId: 'u1', match: m });
    expect(added).toBe(2);
    const rows = await db.list_item.toArray();
    expect(rows.map((r) => [r.name, r.quantity, r.unit, r.source, r.list_id]).sort()).toEqual([
      ['Flour', 200, 'g', 'manual', 'l1'],
      ['Milk', 1, 'l', 'manual', 'l1'],
    ]);
    expect(await db.outbox.count()).toBe(2);
    await db.close();
  });
});
