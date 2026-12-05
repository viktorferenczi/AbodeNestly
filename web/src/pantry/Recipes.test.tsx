import type { Household, PantryItem, Profile, Recipe as RecipeRow, RecipeIngredient as RecipeIngredientRow, ShoppingList } from '@abodenestly/contract';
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
import { RecipeDetail } from './RecipeDetail.tsx';
import { Recipes } from './Recipes.tsx';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const recipe = (id: string, name: string): RecipeRow => ({ id, household_id: 'h1', name, instructions: 'Mix and fry.', deleted_at: null }) as RecipeRow;
const ing = (id: string, recipe_id: string, name: string, quantity: number | null, unit: string | null = null): RecipeIngredientRow => ({
  id,
  household_id: 'h1',
  recipe_id,
  name,
  quantity,
  unit,
  deleted_at: null,
}) as RecipeIngredientRow;
const stock = (name: string, quantity: number, unit: string | null = null) =>
  ({ id: `p-${name}`, household_id: 'h1', name, quantity, unit, deleted_at: null }) as PantryItem;
const list = { id: 'l1', household_id: 'h1', name: 'Groceries', store_id: null, is_template: false, archived_at: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z' } as ShoppingList;

async function seed({ recipes = [] as RecipeRow[], ingredients = [] as RecipeIngredientRow[], items = [] as PantryItem[] } = {}) {
  const db = await openHouseholdDb('h1');
  await db.recipe.bulkPut(recipes);
  await db.recipe_ingredient.bulkPut(ingredients);
  await db.pantry_item.bulkPut(items);
  await db.shopping_list.put(list);
  await db.close();
}

async function renderAt(path: string, household = house()) {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household, role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const sync = new FakeSync();
  const wrap = (el: React.ReactNode) => <SyncProvider engine={sync}>{el}</SyncProvider>;
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          { path: '/', element: <p>home</p> },
          {
            element: <RequireModule module="pantry" />,
            children: [
              { path: '/pantry/recipes', element: wrap(<Recipes />) },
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
}

async function stored() {
  const db = await openHouseholdDb('h1');
  const out = { items: await db.list_item.toArray(), outbox: await db.outbox.toArray(), recipes: await db.recipe.toArray() };
  await db.close();
  return out;
}

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => {
  cleanup();
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
});

const pancakes = () => ({
  recipes: [recipe('r1', 'Pancakes'), recipe('r2', 'Omelette')],
  ingredients: [ing('i1', 'r1', 'Flour', 500, 'g'), ing('i2', 'r1', 'Milk', 1, 'l'), ing('i3', 'r2', 'Eggs', 2)],
  items: [stock('Flour', 800, 'g'), stock('Eggs', 6)],
});

describe('PANT-12: recipe list (D6)', () => {
  it('populated: rows show "n of m in stock"; Can make lists only the full ones', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes');
    const rows = await screen.findByRole('list', { name: 'Recipes' });
    expect(within(rows).getByText('1 of 2 in stock')).toBeTruthy();
    expect(within(rows).getByText('1 of 1 in stock')).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: 'Can make' }));
    await waitFor(() => expect(within(screen.getByRole('list', { name: 'Recipes' })).queryByText('Pancakes')).toBeNull());
    expect(within(screen.getByRole('list', { name: 'Recipes' })).getByText('Omelette')).toBeTruthy();
  });

  it('tapping a recipe opens its detail', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes');
    fireEvent.click(await screen.findByRole('button', { name: /Pancakes/ }));
    expect(await screen.findByRole('list', { name: 'Ingredients' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Pancakes' })).toBeTruthy();
  });

  it('pantry off: the screens are not reachable and nothing errors', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes', house({ module_pantry: false }));
    expect(await screen.findByText('home')).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Recipes' })).toBeNull();
  });

  it('AC5: no recipes shows the empty state', async () => {
    await seed();
    await renderAt('/pantry/recipes');
    expect(await screen.findByText('Add your first recipe')).toBeTruthy();
  });

  it('can-make-empty: recipes exist but none can be made', async () => {
    await seed({ recipes: [recipe('r1', 'Pancakes')], ingredients: [ing('i1', 'r1', 'Milk', 1, 'l')] });
    await renderAt('/pantry/recipes?show=can');
    expect(await screen.findByText('Nothing you can make yet')).toBeTruthy();
  });

  it('AC6: offline it still matches from local quantities', async () => {
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    await seed(pancakes());
    await renderAt('/pantry/recipes?show=can');
    expect(await screen.findByText('Omelette')).toBeTruthy();
  });

  it('adds a recipe through the sheet', async () => {
    await seed();
    await renderAt('/pantry/recipes');
    fireEvent.click(await screen.findByRole('button', { name: 'Add recipe' }));
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Soup' } });
    fireEvent.change(screen.getByLabelText('Ingredients'), { target: { value: '2 carrot\nsalt' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect((await stored()).recipes.map((r) => r.name)).toEqual(['Soup']));
    expect((await stored()).outbox).toHaveLength(3);
  });
});

describe('PANT-12: recipe detail (D7)', () => {
  it('AC2 missing-some: the missing row is flagged, the others are checked', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes/r1');
    const rows = await screen.findByRole('list', { name: 'Ingredients' });
    const [flour, milk] = within(rows).getAllByRole('listitem');
    expect(flour!.getAttribute('data-in-stock')).toBe('true');
    expect(milk!.getAttribute('data-in-stock')).toBe('false');
    expect(screen.getByText('Mix and fry.')).toBeTruthy();
  });

  it('all-in-stock: nothing to add, so no Add missing button', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes/r2');
    await screen.findByRole('list', { name: 'Ingredients' });
    expect(screen.queryByRole('button', { name: 'Add missing to list' })).toBeNull();
  });

  it('AC3: Add missing to list writes the missing ingredients as list items', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes/r1');
    fireEvent.click(await screen.findByRole('button', { name: 'Add missing to list' }));
    await screen.findByText('Added 1 item to Groceries');
    const { items } = await stored();
    expect(items.map((i) => [i.name, i.quantity, i.unit, i.source])).toEqual([['Milk', 1, 'l', 'manual']]);
  });

  it('AC4: shopping off hides Add missing', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes/r1', house({ module_shopping: false }));
    await screen.findByRole('list', { name: 'Ingredients' });
    expect(screen.queryByRole('button', { name: 'Add missing to list' })).toBeNull();
  });

  it('edit: saving a new name patches only the name', async () => {
    await seed(pancakes());
    await renderAt('/pantry/recipes/r1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Crepes' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect((await stored()).outbox).toHaveLength(1));
    const { outbox } = await stored();
    expect(outbox[0]!.payload).toMatchObject({ table: 'recipe', data: { name: 'Crepes' } });
  });

  it('a recipe deleted elsewhere shows "This recipe is gone"', async () => {
    await seed();
    await renderAt('/pantry/recipes/nope');
    expect(await screen.findByText('This recipe is gone')).toBeTruthy();
  });
});
