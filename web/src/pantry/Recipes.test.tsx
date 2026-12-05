import type { Household, ListItem, PantryItem, Profile, Recipe, RecipeIngredient, ShoppingList } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { RequireModule } from '../app/RequireModule.tsx';
import { Shell } from '../app/Shell.tsx';
import { ApiProvider } from '../core/api/ApiProvider.tsx';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { AuthProvider } from '../core/auth/AuthProvider.tsx';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { writeLastHousehold } from '../core/auth/lastHousehold.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { PantryOverview } from './PantryOverview.tsx';
import { RecipeDetail, RecipeList } from './Recipes.tsx';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const pantry = (name: string, quantity = 1, unit: string | null = null) =>
  ({ id: `p-${name}`, household_id: 'h1', name, name_key: name.toLowerCase(), quantity, unit, location_id: null, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null }) as PantryItem;
const recipe = (id: string, name: string, instructions: string | null = null) =>
  ({ id, household_id: 'h1', name, instructions, deleted_at: null, created_at: '2026-11-01T00:00:00Z', updated_at: '2026-11-01T00:00:00Z', sync_seq: 1 }) as Recipe;
const ing = (id: string, recipe_id: string, name: string, quantity: number | null = null, unit: string | null = null) =>
  ({ id, household_id: 'h1', recipe_id, name, name_key: name.toLowerCase(), quantity, unit, deleted_at: null, created_at: '2026-11-01T00:00:00Z', updated_at: '2026-11-01T00:00:00Z', sync_seq: 1 }) as RecipeIngredient;
const shoppingList = (id: string, name: string) =>
  ({ id, household_id: 'h1', name, created_at: '2026-11-01T00:00:00Z', archived_at: null, is_template: false, deleted_at: null }) as ShoppingList;

type Seed = { items?: PantryItem[]; recipes?: Recipe[]; ingredients?: RecipeIngredient[]; lists?: ShoppingList[]; listItems?: ListItem[] };
async function seed({ items = [], recipes = [], ingredients = [], lists = [], listItems = [] }: Seed) {
  const db = await openHouseholdDb('h1');
  await db.pantry_item.bulkPut(items);
  await db.recipe.bulkPut(recipes);
  await db.recipe_ingredient.bulkPut(ingredients);
  await db.shopping_list.bulkPut(lists);
  await db.list_item.bulkPut(listItems);
  await db.close();
}

async function renderAt(path: string, household = house()) {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household, role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const wrap = (el: React.ReactNode) => <SyncProvider engine={new FakeSync()}>{el}</SyncProvider>;
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          { path: '/', element: <p>home</p> },
          {
            element: <RequireModule module="pantry" />,
            children: [
              { path: '/pantry', element: wrap(<PantryOverview />) },
              { path: '/pantry/recipes', element: wrap(<RecipeList />) },
              { path: '/pantry/recipes/:id', element: wrap(<RecipeDetail />) },
            ],
          },
        ],
      },
    ],
    { initialEntries: [path] },
  );
  render(
    <AuthProvider client={auth}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
  return router;
}

const db = () => openHouseholdDb('h1');

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

const soup = [recipe('r1', 'Leek soup', 'Boil the leeks.'), recipe('r2', 'Pancakes')];
const soupIngredients = [ing('i1', 'r1', 'Leek', 2), ing('i2', 'r1', 'Cream', 1, 'dl'), ing('i3', 'r2', 'Flour', 200, 'g'), ing('i4', 'r2', 'Egg', 2)];

describe('PANT-12: recipe list (D6)', () => {
  it('PANT-12: empty state offers the first recipe', async () => {
    await seed({});
    await renderAt('/pantry/recipes');
    expect(await screen.findByText('No recipes yet')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Add your first recipe' })).toBeTruthy();
  });

  it('PANT-12: AC1/AC6 rows show "n of m in stock" and Can make lists only the complete ones, from local stock', async () => {
    await seed({ items: [pantry('Leek', 3), pantry('Cream', 2, 'dl'), pantry('Flour', 500, 'g')], recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes');
    const list = await screen.findByRole('list', { name: 'Recipes' });
    expect(within(list).getByText('Leek soup').closest('li')!.textContent).toContain('2 of 2 in stock');
    expect(within(list).getByText('Pancakes').closest('li')!.textContent).toContain('1 of 2 in stock');
    fireEvent.click(screen.getByRole('radio', { name: 'Can make' }));
    const filtered = await screen.findByRole('list', { name: 'Recipes' });
    expect(within(filtered).queryByText('Pancakes')).toBeNull();
    expect(within(filtered).getByText('Leek soup')).toBeTruthy();
  });

  it('PANT-12: can-make-empty state when nothing is complete', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes?show=can-make');
    expect(await screen.findByText('Nothing to cook right now')).toBeTruthy();
  });

  it('PANT-12: a row opens the detail', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes');
    fireEvent.click(await screen.findByText('Pancakes'));
    expect(await screen.findByRole('heading', { name: 'Pancakes' })).toBeTruthy();
  });

  it('PANT-12: + creates a recipe with ingredients through the outbox and opens it', async () => {
    await seed({});
    await renderAt('/pantry/recipes');
    fireEvent.click(await screen.findByRole('button', { name: 'Add recipe' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Toast' } });
    fireEvent.change(screen.getByLabelText('Ingredient 1 name'), { target: { value: 'Bread' } });
    fireEvent.change(screen.getByLabelText('Ingredient 1 amount'), { target: { value: '2' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByRole('heading', { name: 'Toast' })).toBeTruthy();
    const d = await db();
    expect(await d.recipe.count()).toBe(1);
    expect(await d.recipe_ingredient.count()).toBe(1);
    expect((await d.outbox.toArray()).map((o) => o.table)).toEqual(['recipe', 'recipe_ingredient']);
    await d.close();
  });

  it('PANT-12: saving without a name shows the error and writes nothing', async () => {
    await seed({});
    await renderAt('/pantry/recipes');
    fireEvent.click(await screen.findByRole('button', { name: 'Add recipe' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Enter a name')).toBeTruthy();
    const d = await db();
    expect(await d.recipe.count()).toBe(0);
    await d.close();
  });

  it('PANT-12: the pantry header links to Recipes', async () => {
    await seed({});
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('link', { name: 'Recipes' }));
    expect(await screen.findByText('No recipes yet')).toBeTruthy();
  });

  it('PANT-12: with the pantry module off the screen renders nothing', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes', house({ module_pantry: false }));
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByText('Leek soup')).toBeNull();
  });
});

describe('PANT-12: recipe detail (D7)', () => {
  it('PANT-12: AC2 missing ingredients are marked, stocked ones are checked, and the instructions show', async () => {
    await seed({ items: [pantry('Leek', 3)], recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes/r1');
    const list = await screen.findByRole('list', { name: 'Ingredients' });
    expect(within(list).getByText('2 Leek').closest('li')!.textContent).toContain('In stock');
    expect(within(list).getByText('1 dl Cream').closest('li')!.textContent).toContain('Missing');
    expect(screen.getByText('Boil the leeks.')).toBeTruthy();
    expect(screen.getByText('1 of 2 in stock')).toBeTruthy();
  });

  it('PANT-12: all-in-stock shows "You have everything" and no Add missing button', async () => {
    await seed({ items: [pantry('Leek', 3), pantry('Cream', 1, 'dl')], recipes: soup, ingredients: soupIngredients, lists: [shoppingList('L1', 'Groceries')] });
    await renderAt('/pantry/recipes/r1');
    expect(await screen.findByText('You have everything')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Add missing to list' })).toBeNull();
  });

  it('PANT-12: AC3 Add missing to list writes list items with source recipe, once', async () => {
    await seed({ items: [pantry('Leek', 3)], recipes: soup, ingredients: soupIngredients, lists: [shoppingList('L1', 'Groceries')] });
    await renderAt('/pantry/recipes/r1');
    fireEvent.click(await screen.findByRole('button', { name: 'Add missing to list' }));
    expect(await screen.findByText('Added 1 item to Groceries')).toBeTruthy();
    const d = await db();
    const rows = await d.list_item.toArray();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ list_id: 'L1', name: 'Cream', quantity: 1, unit: 'dl', source: 'recipe' });
    expect((await d.outbox.toArray()).map((o) => o.table)).toEqual(['list_item']);
    await d.close();
    // The item is now on the list, so the button has nothing left to add.
    await waitFor(() => expect((screen.getByRole('button', { name: 'Add missing to list' }) as HTMLButtonElement).disabled).toBe(true));
  });

  it('PANT-12: AC4 the button is hidden when the shopping module is off', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients, lists: [shoppingList('L1', 'Groceries')] });
    await renderAt('/pantry/recipes/r1', house({ module_shopping: false }));
    expect(await screen.findByRole('list', { name: 'Ingredients' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Add missing to list' })).toBeNull();
  });

  it('PANT-12: with shopping on but no list it explains instead of showing the button', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes/r1');
    expect(await screen.findByText('Create a shopping list to add what is missing.')).toBeTruthy();
  });

  it('PANT-12: edit changes the name and drops an ingredient', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes/r1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Cream of leek' } });
    fireEvent.click(screen.getByRole('button', { name: 'Remove ingredient 2' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByRole('heading', { name: 'Cream of leek' })).toBeTruthy();
    const d = await db();
    expect((await d.recipe_ingredient.get('i2'))!.deleted_at).not.toBeNull();
    await d.close();
  });

  it('PANT-12: Delete recipe soft deletes and returns to the list', async () => {
    await seed({ recipes: soup, ingredients: soupIngredients });
    await renderAt('/pantry/recipes/r1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Delete recipe' }));
    expect(await screen.findByRole('heading', { name: 'Recipes' })).toBeTruthy();
    const d = await db();
    expect((await d.recipe.get('r1'))!.deleted_at).not.toBeNull();
    await d.close();
  });

  it('PANT-12: an unknown recipe shows not found', async () => {
    await seed({});
    await renderAt('/pantry/recipes/nope');
    expect(await screen.findByText('Recipe not found')).toBeTruthy();
  });

  it('PANT-12: AC6 offline it still computes from local quantities', async () => {
    Object.defineProperty(navigator, 'onLine', { configurable: true, value: false });
    try {
      await seed({ items: [pantry('Leek', 3), pantry('Cream', 1, 'dl')], recipes: soup, ingredients: soupIngredients });
      await renderAt('/pantry/recipes');
      expect((await screen.findByText('Leek soup')).closest('li')!.textContent).toContain('2 of 2 in stock');
    } finally {
      Object.defineProperty(navigator, 'onLine', { configurable: true, value: true });
    }
  });
});
