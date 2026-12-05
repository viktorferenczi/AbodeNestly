import type { Household, ListItem, PantryItem, Profile, ShoppingList } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { RequireModule } from './RequireModule.tsx';
import { Shell } from './Shell.tsx';
import { ApiProvider } from '../core/api/ApiProvider.tsx';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { AuthProvider } from '../core/auth/AuthProvider.tsx';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { writeLastHousehold } from '../core/auth/lastHousehold.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { ListDetail } from '../shopping/ListDetail.tsx';
import { restockFromListItem } from '../pantry/Restock.ts';

vi.mock('../shopping/Lists.ts', async (orig) => ({ ...(await orig<typeof import('../shopping/Lists.ts')>()), UNDO_MS: 150 }));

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
              { path: '/shopping/:listId', element: <SyncProvider engine={sync}><ListDetail onRestock={restockFromListItem} /></SyncProvider> },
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

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => {
  cleanup();
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
});




const WINDOW = { timeout: 2000 };
const eggs = (over: Partial<ListItem> = {}) => item('1', 'a', 'Eggs', { source: 'pantry', pantry_item_id: 'p1', quantity: 2, ...over });

async function seedWithStock(items: ListItem[]) {
  await seed([list('a', 'Groceries')], items);
  const db = await openHouseholdDb('h1');
  await db.pantry_item.put({ id: 'p1', household_id: 'h1', name: 'Eggs', quantity: 3, unit: null, deleted_at: null } as PantryItem);
  await db.close();
}
async function pantry() {
  const db = await openHouseholdDb('h1');
  const out = { qty: (await db.pantry_item.get('p1'))!.quantity, outbox: (await db.outbox.toArray()).filter((o) => (o.payload as { table: string }).table === 'pantry_item') };
  await db.close();
  return out;
}

describe('PANT-15: Restock pantry? answers', () => {
  it('AC1: Yes queues a restocked delta of the list quantity', async () => {
    await seedWithStock([eggs()]);
    await renderDetail();
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Eggs' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Yes' }));
    await waitFor(async () => expect((await pantry()).outbox).toHaveLength(1), WINDOW);
    const { outbox, qty } = await pantry();
    expect(outbox[0]!.payload).toMatchObject({ op: 'delta', row_id: 'p1', data: { delta: 2, reason: 'restocked' } });
    expect(qty).toBe(5);
  });

  it('AC4: offline, Yes still adds the delta to the local quantity and the outbox', async () => {
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    await seedWithStock([eggs({ quantity: null })]);
    await renderDetail();
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Eggs' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Yes' }));
    await waitFor(async () => expect((await pantry()).qty).toBe(4), WINDOW);
    expect((await pantry()).outbox).toHaveLength(1);
  });

  it('AC3: No queues no movement', async () => {
    await seedWithStock([eggs()]);
    await renderDetail();
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Check off Eggs' }));
    fireEvent.click(await screen.findByRole('button', { name: 'No' }));
    await new Promise((r) => setTimeout(r, 300));
    const { outbox, qty } = await pantry();
    expect(outbox).toHaveLength(0);
    expect(qty).toBe(3);
  });
});
