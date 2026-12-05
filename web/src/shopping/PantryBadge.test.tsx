import type { Household, ListItem, Profile, ShoppingList } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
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
import { ListDetail } from './ListDetail.tsx';

vi.mock('./Lists.ts', async (orig) => ({ ...(await orig<typeof import('./Lists.ts')>()), UNDO_MS: 150 }));

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const list = (id: string, name: string, over: Partial<ShoppingList> = {}) =>
  ({ id, household_id: 'h1', name, store_id: null, is_template: false, archived_at: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', ...over }) as ShoppingList;
const item = (id: string, list_id: string, name: string, over: Partial<ListItem> = {}) =>
  ({ id, household_id: 'h1', list_id, name, name_key: name.toLowerCase(), checked: false, deleted_at: null, created_at: `2026-01-01T00:00:0${id.length}Z`, ...over }) as ListItem;

async function seed(lists: ShoppingList[], items: ListItem[] = []) {
  const db = await openHouseholdDb('h1');
  await db.shopping_list.bulkPut(lists);
  await db.list_item.bulkPut(items);
  await db.close();
}

async function renderDetail(path = '/shopping/a', household = house()) {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household, role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const sync = new FakeSync();
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          { path: '/', element: <p>home</p> },
          {
            element: <RequireModule module="shopping" />,
            children: [
              { path: '/shopping', element: <p>lists</p> },
              { path: '/shopping/:listId', element: <SyncProvider engine={sync}><ListDetail /></SyncProvider> },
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
  return { sync, router };
}

async function stored() {
  const db = await openHouseholdDb('h1');
  const [items, out] = [await db.list_item.toArray(), await db.outbox.toArray()];
  await db.close();
  return { items, out };
}

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => {
  cleanup();
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
});



const WINDOW = { timeout: 2000 };
const pantryItem = (over: Partial<ListItem> = {}) => item('1', 'a', 'Milk', { source: 'pantry', ...over });

describe('SHOP-16: pantry-sourced items', () => {
  it('AC1: a pantry-sourced item shows the "from pantry" badge, a manual one does not', async () => {
    await seed([list('a', 'Groceries')], [pantryItem(), item('22', 'a', 'Bread', { source: 'manual' })]);
    await renderDetail();
    expect(await screen.findAllByText('from pantry')).toHaveLength(1);
  });

  it('AC5: the badge renders offline from the local row', async () => {
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    await seed([list('a', 'Groceries')], [pantryItem()]);
    await renderDetail();
    expect(await screen.findByText('from pantry')).toBeTruthy();
  });

  it('AC2: checking it off asks "Restock pantry?" with Yes and No', async () => {
    await seed([list('a', 'Groceries')], [pantryItem()]);
    await renderDetail();
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Milk' }));
    expect(await screen.findByText('Restock pantry?')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Yes' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'No' })).toBeTruthy();
  });

  it('AC3: No dismisses the prompt and the item is still checked off, with no pantry write', async () => {
    await seed([list('a', 'Groceries')], [pantryItem()]);
    await renderDetail();
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Milk' }));
    fireEvent.click(await screen.findByRole('button', { name: 'No' }));
    expect(screen.queryByText('Restock pantry?')).toBeNull();
    await waitFor(async () => expect((await stored()).items[0]!.checked).toBe(true), WINDOW);
    const { out } = await stored();
    expect(out.every((o) => (o.payload as { table: string }).table === 'list_item')).toBe(true);
  });

  it('Yes dismisses the prompt too (X2 does the restock)', async () => {
    await seed([list('a', 'Groceries')], [pantryItem()]);
    await renderDetail();
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Milk' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Yes' }));
    expect(screen.queryByText('Restock pantry?')).toBeNull();
  });

  it('AC4: pantry off shows no badge and no prompt', async () => {
    await seed([list('a', 'Groceries')], [pantryItem()]);
    await renderDetail('/shopping/a', house({ module_pantry: false }));
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Milk' }));
    expect(screen.queryByText('from pantry')).toBeNull();
    expect(screen.queryByText('Restock pantry?')).toBeNull();
  });
});
