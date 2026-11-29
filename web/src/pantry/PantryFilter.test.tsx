import type { Household, Location, Profile } from '@abodenestly/contract';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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
import { PantryOverview } from './PantryOverview.tsx';
import { PantrySettings } from './PantrySettings.tsx';
import type { PantryItem } from '@abodenestly/contract';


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
              { path: '/pantry/settings', element: wrap(<PantrySettings />) },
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

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

const stock = () => [
  item('i1', 'Milk', 'f'),
  item('i2', 'Cheese', 'f'),
  item('i3', 'Peas', 'z'),
  item('i4', 'Oat milk', 'p'),
];
const box = () => screen.getByRole('searchbox', { name: 'Search pantry' }) as HTMLInputElement;
const shown = (name: string) => screen.queryByRole('button', { name: new RegExp(`^${name}`) });
const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));

describe('PANT-06: search and filter (D1)', () => {
  it('PANT-06: AC1 typing a name shows only matches after 150 ms', async () => {
    await seed(defaults(), stock());
    await renderAt('/pantry');
    await screen.findByRole('button', { name: /^Milk/ });
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    fireEvent.change(box(), { target: { value: 'milk' } });
    act(() => void vi.advanceTimersByTime(149));
    expect(shown('Peas')).toBeTruthy();
    act(() => void vi.advanceTimersByTime(1));
    expect(shown('Peas')).toBeNull();
    expect(shown('Cheese')).toBeNull();
    expect(shown('Milk')).toBeTruthy();
    expect(shown('Oat milk')).toBeTruthy();
  });

  it('PANT-06: AC2 picking Fridge hides the other places, and the search combines with it', async () => {
    await seed(defaults(), stock());
    const { router } = await renderAt('/pantry');
    await screen.findByRole('button', { name: /^Milk/ });
    fireEvent.click(screen.getByRole('radio', { name: 'Fridge' }));
    await waitFor(() => expect(shown('Peas')).toBeNull());
    expect(shown('Oat milk')).toBeNull();
    expect(shown('Cheese')).toBeTruthy();
    fireEvent.change(box(), { target: { value: 'mil' } });
    await waitFor(() => expect(shown('Cheese')).toBeNull());
    expect(shown('Milk')).toBeTruthy();
    await waitFor(() => expect(router.state.location.search).toBe('?location=f&q=mil'));
  });

  it('PANT-06: AC3 nothing matching the query shows the filtered-empty state', async () => {
    await seed(defaults(), stock());
    await renderAt('/pantry');
    await screen.findByRole('button', { name: /^Milk/ });
    fireEvent.change(box(), { target: { value: 'zzz' } });
    expect(await screen.findByRole('heading', { name: 'No items match "zzz"' })).toBeTruthy();
    expect(screen.getByText('Try another name or place.')).toBeTruthy();
    expect(box()).toBeTruthy();
  });

  it('PANT-06: AC3 an empty place with no query keeps "Nothing in <place> yet"', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f')]);
    await renderAt('/pantry?location=z');
    expect(await screen.findByRole('heading', { name: 'Nothing in Freezer yet' })).toBeTruthy();
  });

  it('PANT-06: a query that matches nothing in the picked place shows the filtered-empty state', async () => {
    await seed(defaults(), stock());
    await renderAt('/pantry?location=z&q=milk');
    expect(await screen.findByRole('heading', { name: 'No items match "milk"' })).toBeTruthy();
  });

  it('PANT-06: a household with no items shows the empty state and no search field', async () => {
    await seed();
    await renderAt('/pantry');
    expect(await screen.findByText("Add what's in your fridge")).toBeTruthy();
    expect(screen.queryByRole('searchbox')).toBeNull();
  });

  it('PANT-06: AC4 offline (no network at all) the search filters local rows without fetch', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    await seed(defaults(), stock());
    await renderAt('/pantry');
    await screen.findByRole('button', { name: /^Milk/ });
    fireEvent.change(box(), { target: { value: 'peas' } });
    await waitFor(() => expect(shown('Milk')).toBeNull());
    expect(shown('Peas')).toBeTruthy();
    expect(fetchSpy).not.toHaveBeenCalled();
    fetchSpy.mockRestore();
  });

  it('PANT-06: the search survives a remount through ?q=', async () => {
    await seed(defaults(), stock());
    const first = await renderAt('/pantry');
    await screen.findByRole('button', { name: /^Milk/ });
    fireEvent.change(box(), { target: { value: 'peas' } });
    await waitFor(() => expect(first.router.state.location.search).toBe('?q=peas'));
    cleanup();
    await renderAt('/pantry?q=peas');
    await screen.findByRole('button', { name: /^Peas/ });
    expect(box().value).toBe('peas');
    expect(shown('Milk')).toBeNull();
  });

  it('PANT-06: the clear button and Escape reset the search', async () => {
    await seed(defaults(), stock());
    const { router } = await renderAt('/pantry?q=peas');
    await screen.findByRole('button', { name: /^Peas/ });
    expect(shown('Milk')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Clear search' }));
    await waitFor(() => expect(shown('Milk')).toBeTruthy());
    expect(box().value).toBe('');
    await waitFor(() => expect(router.state.location.search).toBe(''));
    fireEvent.change(box(), { target: { value: 'cheese' } });
    await waitFor(() => expect(shown('Milk')).toBeNull());
    fireEvent.keyDown(box(), { key: 'Escape' });
    await waitFor(() => expect(shown('Milk')).toBeTruthy());
    expect(box().value).toBe('');
    await wait(200);
    expect(router.state.location.search).toBe('');
  });

  it('PANT-06: an open stepper stays open while filtering unless its row is filtered out', async () => {
    await seed(defaults(), stock());
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Adjust quantity of Milk' }));
    expect(screen.getByRole('button', { name: 'Use one Milk' })).toBeTruthy();
    fireEvent.change(box(), { target: { value: 'mil' } });
    await waitFor(() => expect(shown('Cheese')).toBeNull());
    expect(screen.getByRole('button', { name: 'Use one Milk' })).toBeTruthy();
  });
});
