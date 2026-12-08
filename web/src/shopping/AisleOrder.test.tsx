import type { Household, ListItem, Profile, ShoppingList, Store } from '@abodenestly/contract';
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
import { ListDetail } from './ListDetail.tsx';
import { StoreDetail } from './StoreDetail.tsx';
import { Stores } from './Stores.tsx';

const house = () => ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true }) as Household;
const store = (id: string, name: string) => ({ id, household_id: 'h1', name, deleted_at: null }) as Store;
const list = (id: string, store_id: string | null) =>
  ({ id, household_id: 'h1', name: 'Groceries', store_id, is_template: false, archived_at: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z' }) as ShoppingList;
const item = (id: string, name: string, n: number) =>
  ({ id, household_id: 'h1', list_id: 'a', name, name_key: name.toLowerCase(), checked: false, deleted_at: null, created_at: `2026-01-01T00:00:0${n}Z` }) as ListItem;
const order = (name_key: string, mean_position: number, samples = 1) => ({ household_id: 'h1', store_id: 's1', name_key, mean_position, samples });

async function seed(orders: ReturnType<typeof order>[], opts: { storeOnList?: boolean } = {}) {
  const db = await openHouseholdDb('h1');
  await db.store.bulkPut([store('s1', 'Lidl')]);
  await db.shopping_list.bulkPut([list('a', opts.storeOnList === false ? null : 's1')]);
  await db.list_item.bulkPut([item('i1', 'Milk', 1), item('i2', 'Bread', 2), item('i3', 'Eggs', 3)]);
  await db.store_item_order.bulkPut(orders);
  await db.close();
}

async function renderAt(path: string) {
  const api = new FakeApiClient();
  const household = house();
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
            element: <RequireModule module="shopping" />,
            children: [
              { path: '/shopping', element: <p>lists</p> },
              { path: '/shopping/stores', element: wrap(<Stores />) },
              { path: '/shopping/stores/:id', element: wrap(<StoreDetail />) },
              { path: '/shopping/:listId', element: wrap(<ListDetail />) },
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
  return { auth, router };
}

const names = () => within(screen.getByRole('list', { name: 'Aisle order' })).getAllByRole('listitem').map((li) => li.querySelector('span:nth-of-type(2)')?.textContent);
async function storedOrders() {
  const db = await openHouseholdDb('h1');
  const rows = await db.store_item_order.toArray();
  await db.close();
  return rows;
}

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('SHOP-06: the list sorts by aisle order', () => {
  const rowNames = async () => (await screen.findAllByRole('button', { name: /^(Milk|Bread|Eggs)/ })).map((b) => /^(Milk|Bread|Eggs)/.exec(b.textContent ?? '')?.[1]);

  it('AC1 and AC2 learned items come first by mean_position, the unseen one last', async () => {
    await seed([order('eggs', 1), order('milk', 4)]);
    await renderAt('/shopping/a');
    expect(await rowNames()).toEqual(['Eggs', 'Milk', 'Bread']);
  });

  it('AC3 a list without a store is not sorted by learned order', async () => {
    await seed([order('eggs', 1), order('milk', 4)], { storeOnList: false });
    await renderAt('/shopping/a');
    expect(await rowNames()).toEqual(['Milk', 'Bread', 'Eggs']);
  });

  it('AC6 offline it is the last synced order, read from the local database', async () => {
    await seed([order('bread', 0)]);
    await renderAt('/shopping/a');
    expect(await rowNames()).toEqual(['Bread', 'Milk', 'Eggs']);
  });
});

describe('SHOP-06: store detail (C5)', () => {
  it('a store row opens its aisle order', async () => {
    await seed([order('milk', 1)]);
    const { router } = await renderAt('/shopping/stores');
    fireEvent.click(await screen.findByRole('button', { name: /^Lidl/ }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/shopping/stores/s1'));
    expect(await screen.findByRole('heading', { name: 'Lidl' })).toBeTruthy();
  });

  it('no-data shows the explanation and no Reset learning', async () => {
    await seed([]);
    await renderAt('/shopping/stores/s1');
    expect(await screen.findByText('Nothing learned yet')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Reset learning' })).toBeNull();
  });

  it('populated lists the learned names first stop first', async () => {
    await seed([order('milk', 5), order('eggs', 1)]);
    await renderAt('/shopping/stores/s1');
    await screen.findByRole('list', { name: 'Aisle order' });
    expect(names()).toEqual(['Eggs', 'Milk']);
  });

  it('AC4 moving an item down writes a position between its new neighbours with samples 5', async () => {
    await seed([order('eggs', 0), order('milk', 1), order('bread', 2)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    fireEvent.click(await screen.findByRole('button', { name: 'Move Eggs down' }));
    await waitFor(() => expect(auth.upsertStoreItemOrderCalls).toHaveLength(1));
    expect(auth.upsertStoreItemOrderCalls[0]).toEqual({ household_id: 'h1', store_id: 's1', name_key: 'eggs', mean_position: 1.5, samples: 5 });
    await waitFor(async () => expect((await storedOrders()).find((o) => o.name_key === 'eggs')).toMatchObject({ mean_position: 1.5, samples: 5 }));
    await waitFor(() => expect(names()).toEqual(['Milk', 'Eggs', 'Bread']));
  });

  it('AC4 dropping a dragged row on another puts it in front of the first stop', async () => {
    await seed([order('eggs', 0), order('milk', 1), order('bread', 2)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    const rows = within(await screen.findByRole('list', { name: 'Aisle order' })).getAllByRole('listitem');
    fireEvent.dragStart(rows[2]!);
    fireEvent.drop(rows[0]!);
    await waitFor(() => expect(auth.upsertStoreItemOrderCalls).toHaveLength(1));
    expect(auth.upsertStoreItemOrderCalls[0]).toMatchObject({ name_key: 'bread', mean_position: -1, samples: 5 });
  });

  it('AC4 a move works when positions have gaps (10, 20, 30)', async () => {
    await seed([order('eggs', 10), order('milk', 20), order('bread', 30)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    fireEvent.click(await screen.findByRole('button', { name: 'Move Eggs down' }));
    await waitFor(() => expect(auth.upsertStoreItemOrderCalls).toHaveLength(1));
    expect(auth.upsertStoreItemOrderCalls[0]).toMatchObject({ name_key: 'eggs', mean_position: 25 });
    await waitFor(() => expect(names()).toEqual(['Milk', 'Eggs', 'Bread']));
  });

  it('the first row cannot move up and the last cannot move down', async () => {
    await seed([order('eggs', 0), order('milk', 1)]);
    await renderAt('/shopping/stores/s1');
    expect((await screen.findByRole('button', { name: 'Move Eggs up' })).hasAttribute('disabled')).toBe(true);
    expect(screen.getByRole('button', { name: 'Move Milk down' }).hasAttribute('disabled')).toBe(true);
  });

  it('AC5 Reset learning, once confirmed, deletes the store\'s rows and shows no-data', async () => {
    await seed([order('eggs', 0), order('milk', 1)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    fireEvent.click(await screen.findByRole('button', { name: 'Reset learning' }));
    expect(auth.deleteStoreItemOrdersCalls).toEqual([]);
    fireEvent.click(screen.getByRole('button', { name: 'Reset' }));
    await waitFor(() => expect(auth.deleteStoreItemOrdersCalls).toEqual(['s1']));
    expect(await screen.findByText('Nothing learned yet')).toBeTruthy();
    expect(await storedOrders()).toEqual([]);
  });

  it('Cancel on the reset confirmation deletes nothing', async () => {
    await seed([order('eggs', 0)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    fireEvent.click(await screen.findByRole('button', { name: 'Reset learning' }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(auth.deleteStoreItemOrdersCalls).toEqual([]);
    expect(screen.getByRole('button', { name: 'Reset learning' })).toBeTruthy();
  });

  it('offline a drag changes nothing locally and says so', async () => {
    await seed([order('eggs', 0), order('milk', 1)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    auth.storeItemOrderError = { code: 'network' };
    fireEvent.click(await screen.findByRole('button', { name: 'Move Eggs down' }));
    expect((await screen.findByRole('alert')).textContent).toContain("You're offline");
    expect((await storedOrders()).find((o) => o.name_key === 'eggs')?.mean_position).toBe(0);
    expect(names()).toEqual(['Eggs', 'Milk']);
  });

  it('offline a reset keeps the rows', async () => {
    await seed([order('eggs', 0)]);
    const { auth } = await renderAt('/shopping/stores/s1');
    auth.storeItemOrderError = { code: 'network' };
    fireEvent.click(await screen.findByRole('button', { name: 'Reset learning' }));
    fireEvent.click(screen.getByRole('button', { name: 'Reset' }));
    expect((await screen.findByRole('alert')).textContent).toContain("You're offline");
    expect((await storedOrders()).length).toBe(1);
  });

  it('a deleted or unknown store says it is gone', async () => {
    await seed([]);
    await renderAt('/shopping/stores/nope');
    expect(await screen.findByText('This store is gone')).toBeTruthy();
  });
});
