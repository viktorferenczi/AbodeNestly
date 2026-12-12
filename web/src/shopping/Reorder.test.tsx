import type { Household, ListItem, Profile, ShoppingList, Store } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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

const house = () => ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true }) as Household;
const store = (id: string, name: string) => ({ id, household_id: 'h1', name, deleted_at: null }) as Store;
const list = (id: string, store_id: string | null) =>
  ({ id, household_id: 'h1', name: 'Groceries', store_id, is_template: false, archived_at: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z' }) as ShoppingList;
const item = (id: string, name: string, n: number) =>
  ({ id, household_id: 'h1', list_id: 'a', name, name_key: name.toLowerCase(), checked: false, deleted_at: null, created_at: `2026-01-01T00:00:0${n}Z` }) as ListItem;
type OrderSeed = { household_id: string; store_id: string; name_key: string; mean_position: number; samples: number };

async function seed(orders: OrderSeed[], opts: { storeOnList?: boolean } = {}) {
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


afterEach(() => cleanup());
beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});

const rowNames = async () => (await screen.findAllByRole('button', { name: /^(Milk|Bread|Eggs)/ })).map((b) => /^(Milk|Bread|Eggs)/.exec(b.textContent ?? '')?.[1]);
const stored = async () => {
  const db = await openHouseholdDb('h1');
  const out = { items: await db.list_item.toArray(), outbox: await db.outbox.toArray(), queue: await db.order_queue.toArray() };
  await db.close();
  return out;
};
const longPress = async (name: RegExp) => {
  const surface = (await screen.findByRole('button', { name })).parentElement as HTMLElement;
  fireEvent.pointerDown(surface, { clientX: 5 });
  await screen.findAllByRole('button', { name: /^Move \w+ down$/ }, { timeout: 2000 });
  fireEvent.pointerUp(surface);
};

describe('SHOP-07: drag to reorder (C2)', () => {
  it('AC1 a long-press enters the reordering state with a handle and Done', async () => {
    await seed([]);
    await renderAt('/shopping/a');
    expect(screen.queryByRole('button', { name: 'Done' })).toBeNull();
    await longPress(/^Milk/);
    expect(screen.getByRole('button', { name: 'Done' })).toBeTruthy();
    expect(screen.getAllByRole('button', { name: /^Move \w+ up$/ })).toHaveLength(3);
    fireEvent.click(screen.getByRole('button', { name: 'Done' }));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Done' })).toBeNull());
  });

  it('AC1 starting a drag enters the reordering state too', async () => {
    await seed([]);
    await renderAt('/shopping/a');
    const li = (await screen.findByRole('button', { name: /^Milk/ })).closest('li') as HTMLElement;
    fireEvent.dragStart(li);
    expect(await screen.findByRole('button', { name: 'Done' })).toBeTruthy();
  });

  it('AC2 dropping Milk on Eggs moves it there and sets manual_position', async () => {
    await seed([]);
    await renderAt('/shopping/a');
    const rows = async () => (await screen.findAllByRole('listitem')).filter((li) => li.getAttribute('draggable') === 'true');
    const [milk, , eggs] = await rows();
    fireEvent.dragStart(milk!);
    fireEvent.drop(eggs!);
    await waitFor(async () => expect(await rowNames()).toEqual(['Bread', 'Eggs', 'Milk']));
    const { items } = await stored();
    expect(items.find((i) => i.id === 'i1')?.manual_position).toBe(2);
  });

  it('the move buttons reorder for keyboard users', async () => {
    await seed([]);
    await renderAt('/shopping/a');
    await longPress(/^Milk/);
    fireEvent.click(screen.getByRole('button', { name: 'Move Milk down' }));
    await waitFor(async () => expect(await rowNames()).toEqual(['Bread', 'Milk', 'Eggs']));
  });

  it('AC3 a list with a store queues the teach, which is sent to the server', async () => {
    await seed([]);
    const { auth } = await renderAt('/shopping/a');
    await longPress(/^Milk/);
    fireEvent.click(screen.getByRole('button', { name: 'Move Milk down' }));
    await waitFor(() => expect(auth.upsertStoreItemOrderCalls).toContainEqual({ household_id: 'h1', store_id: 's1', name_key: 'milk', mean_position: 1, samples: 5 }));
    await waitFor(async () => expect((await stored()).queue).toEqual([]));
  });

  it('AC3 a list without a store teaches nothing', async () => {
    await seed([], { storeOnList: false });
    const { auth } = await renderAt('/shopping/a');
    await longPress(/^Milk/);
    fireEvent.click(screen.getByRole('button', { name: 'Move Milk down' }));
    await waitFor(async () => expect((await stored()).outbox.length).toBeGreaterThan(0));
    expect(auth.upsertStoreItemOrderCalls).toEqual([]);
  });

  it('AC4 offline both writes are queued, and the teach is sent when the network returns', async () => {
    await seed([]);
    const { auth } = await renderAt('/shopping/a');
    auth.storeItemOrderError = { code: 'network', message: 'offline' } as never;
    await longPress(/^Milk/);
    fireEvent.click(screen.getByRole('button', { name: 'Move Milk down' }));
    await waitFor(async () => {
      const s = await stored();
      expect(s.outbox.length).toBeGreaterThan(0);
      expect(s.queue).toHaveLength(1);
    });
    auth.storeItemOrderError = null;
    window.dispatchEvent(new Event('online'));
    await waitFor(async () => expect((await stored()).queue).toEqual([]));
    expect(auth.upsertStoreItemOrderCalls.at(-1)).toMatchObject({ name_key: 'milk', mean_position: 1, samples: 5 });
  });
});
