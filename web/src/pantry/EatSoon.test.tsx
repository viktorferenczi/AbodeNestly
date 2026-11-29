import type { Household, Location, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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
import { EatSoon } from './EatSoon.tsx';
import { PantryOverview } from './PantryOverview.tsx';
import type { PantryItem } from '@abodenestly/contract';

vi.mock('./Items.ts', async (orig) => ({ ...(await orig<typeof import('./Items.ts')>()), UNDO_MS: 150 }));

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const defaults = () => [loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer'), loc('p', 'Pantry', 'pantry')];

async function seed(locations: Location[] = defaults(), items: PantryItem[] = []) {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut(locations);
  await db.pantry_item.bulkPut(items);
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
              { path: '/pantry', element: wrap(<PantryOverview />) },
              { path: '/pantry/eat-soon', element: wrap(<EatSoon />) },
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

const item = (id: string, name: string, location_id: string | null, over: Partial<PantryItem> = {}) =>
  ({ id, household_id: 'h1', name, location_id, quantity: 1, unit: null, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null, ...over }) as PantryItem;
const dateStr = (offset: number) => {
  const d = new Date();
  d.setDate(d.getDate() + offset);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
};

async function outbox() {
  const db = await openHouseholdDb('h1');
  const rows = await db.outbox.toArray();
  await db.close();
  return rows.map((r) => r.payload as { table: string; op: string; row_id: string; data?: Record<string, unknown> });
}

const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('PANT-05: eat soon (D3)', () => {
  it('PANT-05: AC1 groups render under their headings: expired under Today, tomorrow, this week', async () => {
    await seed(defaults(), [
      item('a', 'Old milk', 'f', { expires_at: dateStr(-1) }),
      item('b', 'Yogurt', 'f', { expires_at: dateStr(1) }),
      item('c', 'Ham', 'f', { expires_at: dateStr(5) }),
      item('d', 'Far', 'f', { expires_at: dateStr(8) }),
    ]);
    await renderAt('/pantry/eat-soon');
    await screen.findByRole('heading', { name: 'Eat soon' });
    expect(screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['Today', 'Tomorrow', 'This week']);
    expect(within(screen.getByRole('list', { name: 'Tomorrow' })).getByRole('button', { name: /^Yogurt/ })).toBeTruthy();
    expect(within(screen.getByRole('list', { name: 'Today' })).getByText(/^Expired /)).toBeTruthy();
    expect(screen.queryByText('Far')).toBeNull();
  });

  it('PANT-05: AC3 Used hides the row, and after the window the outbox has a used movement, then the delete', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { expires_at: dateStr(1) })]);
    await renderAt('/pantry/eat-soon');
    fireEvent.click(await screen.findByRole('button', { name: 'Used Milk' }));
    expect(screen.getByText('Used Milk')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Used Milk' })).toBeNull();
    await waitFor(async () => expect(await outbox()).toHaveLength(2));
    const out = await outbox();
    expect(out[0]).toMatchObject({ op: 'delta', row_id: 'i1', data: { delta: -1, reason: 'used' } });
    expect(out[1]).toMatchObject({ op: 'delete', row_id: 'i1' });
  });

  it('PANT-05: AC4 Discard queues a discarded movement, then the delete', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { expires_at: dateStr(1) })]);
    await renderAt('/pantry/eat-soon');
    fireEvent.click(await screen.findByRole('button', { name: 'Discard Milk' }));
    expect(screen.getByText('Discarded Milk')).toBeTruthy();
    await waitFor(async () => expect(await outbox()).toHaveLength(2));
    const out = await outbox();
    expect(out[0]).toMatchObject({ op: 'delta', data: { delta: -1, reason: 'discarded' } });
    expect(out[1]).toMatchObject({ op: 'delete', row_id: 'i1' });
  });

  it('PANT-05: Undo inside the window restores the row and writes nothing', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { expires_at: dateStr(1) })]);
    await renderAt('/pantry/eat-soon');
    fireEvent.click(await screen.findByRole('button', { name: 'Used Milk' }));
    fireEvent.click(screen.getByRole('button', { name: 'Undo' }));
    expect(await screen.findByRole('button', { name: 'Used Milk' })).toBeTruthy();
    await wait(300);
    expect(await outbox()).toHaveLength(0);
  });

  it('PANT-05: AC5 with nothing expiring this week the empty copy shows', async () => {
    await seed(defaults(), [item('i1', 'Rice', 'p', { expires_at: dateStr(30) }), item('i2', 'Salt', 'p')]);
    await renderAt('/pantry/eat-soon');
    expect(await screen.findByText('Nothing expiring this week')).toBeTruthy();
  });

  it('PANT-05: AC6 offline (no network at all) the groups render from the local database and Used queues without fetch', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    await seed(defaults(), [item('i1', 'Milk', 'f', { expires_at: dateStr(2) })]);
    await renderAt('/pantry/eat-soon');
    expect(within(await screen.findByRole('list', { name: 'This week' })).getByRole('button', { name: /^Milk/ })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Used Milk' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(2));
    expect(fetchSpy).not.toHaveBeenCalled();
    fetchSpy.mockRestore();
  });

  it('PANT-05: leaving the screen writes what is still waiting', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { expires_at: dateStr(1) })]);
    const { router } = await renderAt('/pantry/eat-soon');
    fireEvent.click(await screen.findByRole('button', { name: 'Used Milk' }));
    await router.navigate('/');
    await waitFor(async () => expect(await outbox()).toHaveLength(2));
  });

  it('PANT-05: D1 has an Eat soon link that opens the screen', async () => {
    await seed();
    const { router } = await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('link', { name: 'Eat soon' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/pantry/eat-soon'));
    expect(await screen.findByRole('heading', { name: 'Eat soon' })).toBeTruthy();
  });

  it('PANT-05: with the pantry module off the screen renders nothing', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { expires_at: dateStr(1) })]);
    await renderAt('/pantry/eat-soon', house({ module_pantry: false }));
    await wait(50);
    expect(screen.queryByTestId('eat-soon')).toBeNull();
  });
});
