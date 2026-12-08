import type { Household, ListItem, Profile, ShoppingList } from '@abodenestly/contract';
import { cleanup, render, screen } from '@testing-library/react';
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

async function seed(lists: ShoppingList[], items: ListItem[] = [], tasks: { id: string; title: string; deleted_at?: string | null }[] = []) {
  const db = await openHouseholdDb('h1');
  await db.shopping_list.bulkPut(lists);
  await db.list_item.bulkPut(items);
  await db.maint_task.bulkPut(tasks.map((t) => ({ household_id: 'h1', deleted_at: null, ...t })));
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

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => {
  cleanup();
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
});



const WINDOW = { timeout: 2000 };
const taskItem = (over: Partial<ListItem> = {}) => item('1', 'a', 'Filter', { source: 'maintenance', maint_task_id: 't1', ...over });
const boiler = { id: 't1', title: 'Boiler service' };

describe('SHOP-17: maintenance-sourced items', () => {
  it('AC1 and AC3: the maintenance row shows "for: Boiler service", the manual row has no badge', async () => {
    await seed([list('a', 'Groceries')], [taskItem(), item('22', 'a', 'Bread', { source: 'manual' })], [boiler]);
    await renderDetail();
    expect(await screen.findAllByText('for: Boiler service')).toHaveLength(1);
    expect(screen.queryAllByText(/^for: /)).toHaveLength(1);
  });

  it('AC2: after the task is renamed the badge shows the new title', async () => {
    await seed([list('a', 'Groceries')], [taskItem()], [boiler]);
    await renderDetail();
    expect(await screen.findByText('for: Boiler service')).toBeTruthy();
    cleanup();
    const db = await openHouseholdDb('h1');
    await db.maint_task.update('t1', { title: 'Boiler check' });
    await db.close();
    await renderDetail();
    expect(await screen.findByText('for: Boiler check')).toBeTruthy();
    expect(screen.queryByText('for: Boiler service')).toBeNull();
  });

  it('AC4: the badge renders offline from local data', async () => {
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    await seed([list('a', 'Groceries')], [taskItem()], [boiler]);
    await renderDetail();
    expect(await screen.findByText('for: Boiler service')).toBeTruthy();
  });

  it('AC5: with maintenance switched off the existing row keeps its badge', async () => {
    await seed([list('a', 'Groceries')], [taskItem()], [boiler]);
    await renderDetail('/shopping/a', house({ module_maintenance: false }));
    expect(await screen.findByText('for: Boiler service')).toBeTruthy();
  });

  it('a task that was soft-deleted still names the job', async () => {
    await seed([list('a', 'Groceries')], [taskItem()], [{ ...boiler, deleted_at: '2026-02-01T00:00:00Z' }]);
    await renderDetail();
    expect(await screen.findByText('for: Boiler service', undefined, WINDOW)).toBeTruthy();
  });
});
