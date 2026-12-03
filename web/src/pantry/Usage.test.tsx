import type { Household, PantryItem, PantryMovement, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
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
import { Usage } from './Usage.tsx';
import { usageModel } from './Usage.ts';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const daysAgo = (n: number) => new Date(Date.now() - n * 86_400_000).toISOString();
const item = (id: string, name: string, unit: string | null = null) =>
  ({ id, household_id: 'h1', name, name_key: name.toLowerCase(), location_id: null, quantity: 1, unit, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null }) as PantryItem;
const mv = (id: string, itemId: string, delta: number, reason: PantryMovement['reason'], at: string) =>
  ({ id, household_id: 'h1', pantry_item_id: itemId, delta, reason, actor_id: null, created_at: at, deleted_at: null }) as PantryMovement;

async function seed(items: PantryItem[], movements: PantryMovement[]) {
  const db = await openHouseholdDb('h1');
  await db.pantry_item.bulkPut(items);
  await db.pantry_movement.bulkPut(movements);
  await db.close();
}

async function renderUsage(household = house(), path = '/pantry/usage') {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household, role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          { path: '/', element: <p>home</p> },
          {
            element: <RequireModule module="pantry" />,
            children: [
              { path: '/pantry', element: <SyncProvider engine={new FakeSync()}><PantryOverview /></SyncProvider> },
              { path: '/pantry/usage', element: <SyncProvider engine={new FakeSync()}><Usage /></SyncProvider> },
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
  // No network is set up for the engine or the API: everything below reads the local database.
}

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('PANT-11: usage (D5)', () => {
  it('PANT-11: AC1 insufficient-data under two weeks of movements', async () => {
    await seed([item('i1', 'Milk', 'l')], [mv('m1', 'i1', -1, 'used', daysAgo(5))]);
    await renderUsage();
    expect(await screen.findByText('Not enough history yet')).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Usage per item' })).toBeNull();
  });

  it('PANT-11: AC2 and AC3 each row shows the name, the per-week figure, the last restocked date and eight bars', async () => {
    await seed(
      [item('i1', 'Milk', 'l')],
      [mv('m1', 'i1', 10, 'added', daysAgo(14)), mv('m2', 'i1', -2, 'used', daysAgo(10)), mv('m3', 'i1', -3, 'used', daysAgo(3))],
    );
    await renderUsage();
    const list = await screen.findByRole('list', { name: 'Usage per item' });
    const row = within(list).getByRole('listitem');
    expect(within(row).getByText('Milk')).toBeTruthy();
    expect(within(row).getByText(/l \/ week$/)).toBeTruthy();
    expect(within(row).getByText(/^Last restocked /)).toBeTruthy();
    expect(within(row).getAllByTestId('usage-bar')).toHaveLength(8);
    expect(within(row).getByRole('img').getAttribute('aria-label')).toContain('0, 0, 0, 0, 0, 0, 2, 3');
  });

  it('PANT-11: AC4 offline it still computes from the local movements', async () => {
    Object.defineProperty(navigator, 'onLine', { configurable: true, value: false });
    try {
      await seed([item('i1', 'Rice', 'kg')], [mv('m1', 'i1', -4, 'used', daysAgo(14))]);
      await renderUsage();
      const row = within(await screen.findByRole('list', { name: 'Usage per item' })).getByRole('listitem');
      expect(within(row).getByText('Rice')).toBeTruthy();
      expect(within(row).getByText(/^Never restocked$/)).toBeTruthy();
    } finally {
      Object.defineProperty(navigator, 'onLine', { configurable: true, value: true });
    }
  });

  it('PANT-11: with the pantry module off the screen renders nothing', async () => {
    await seed([item('i1', 'Milk', 'l')], [mv('m1', 'i1', -1, 'used', daysAgo(14))]);
    await renderUsage(house({ module_pantry: false }));
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByText('Not enough history yet')).toBeNull();
    expect(screen.queryByRole('list', { name: 'Usage per item' })).toBeNull();
  });

  it('PANT-11: the Usage link in the pantry header opens the screen', async () => {
    await seed([item('i1', 'Milk', 'l')], [mv('m1', 'i1', -1, 'used', daysAgo(5))]);
    await renderUsage(house(), '/pantry');
    fireEvent.click(await screen.findByRole('link', { name: 'Usage' }));
    expect(await screen.findByText('Not enough history yet')).toBeTruthy();
  });

  it('PANT-11: same-name items take the non-null unit, and no live items is insufficient data', () => {
    const now = new Date();
    const moves = [mv('m1', 'a', -1, 'used', daysAgo(20))];
    const model = usageModel([item('a', 'Rice', null), item('b', 'rice', 'kg')], moves, now);
    expect(model.rows).toHaveLength(1);
    expect(model.rows[0]!.unit).toBe('kg');
    const gone = { ...item('a', 'Rice'), deleted_at: '2026-11-02T00:00:00Z' } as PantryItem;
    expect(usageModel([gone], moves, now)).toEqual({ state: 'insufficient-data', rows: [] });
  });
});
