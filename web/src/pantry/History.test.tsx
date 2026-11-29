import type { Household, Location, PantryItem, PantryMovement, Profile } from '@abodenestly/contract';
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
import { writeMembersCache } from '../core/membersCache.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { PantryOverview } from './PantryOverview.tsx';

const household = { id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true } as Household;
const fridge = { id: 'f', household_id: 'h1', name: 'Fridge', kind: 'fridge', deleted_at: null } as Location;
const milk = { id: 'i1', household_id: 'h1', name: 'Milk', location_id: 'f', quantity: 3, unit: 'pcs', added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: false, deleted_at: null } as PantryItem;
const mv = (n: number, over: Partial<PantryMovement> = {}) =>
  ({ id: `m${n}`, household_id: 'h1', pantry_item_id: 'i1', delta: -1, reason: 'used', actor_id: 'u1', created_at: new Date(Date.UTC(2026, 10, 1, 8, n)).toISOString(), sync_seq: n, deleted_at: null, ...over }) as PantryMovement;

async function seed(movements: PantryMovement[] = []) {
  const db = await openHouseholdDb('h1');
  await db.location.put(fridge);
  await db.pantry_item.put(milk);
  await db.pantry_movement.bulkPut(movements);
  await db.close();
}

async function open() {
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
          {
            element: <RequireModule module="pantry" />,
            children: [{ path: '/pantry', element: <SyncProvider engine={new FakeSync()}><PantryOverview /></SyncProvider> }],
          },
        ],
      },
    ],
    { initialEntries: ['/pantry'] },
  );
  render(
    <AuthProvider client={auth}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
}

const openItem = async () => fireEvent.click(await screen.findByRole('button', { name: /^Milk/ }));

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('PANT-07: usage history (D2)', () => {
  it('AC1 each row shows the date, the delta, the reason and the member', async () => {
    writeMembersCache('h1', [{ member: { user_id: 'u2', household_id: 'h1', role: 'member' }, profile: { display_name: 'Anna', avatar_path: null } }] as never);
    await seed([mv(1, { delta: 2, reason: 'added', actor_id: 'u2' }), mv(2)]);
    await open();
    await openItem();
    const find = () => screen.queryAllByRole('listitem').filter((r) => /Used|Added/.test(r.textContent ?? ''));
    await waitFor(() => expect(find()).toHaveLength(2));
    const history = find();
    expect(history[0]?.textContent).toMatch(/−1 pcs/);
    expect(history[0]?.textContent).toMatch(/Used/);
    expect(history[0]?.textContent).toMatch(/You/);
    expect(history[0]?.textContent).toMatch(/\d/);
    expect(history[1]?.textContent).toMatch(/\+2 pcs/);
    expect(history[1]?.textContent).toMatch(/Added/);
    expect(history[1]?.textContent).toMatch(/Anna/);
  });

  it('AC2 with no movements it says there is no history yet', async () => {
    await seed();
    await open();
    await openItem();
    expect(await screen.findByRole('heading', { name: 'History' })).toBeTruthy();
    expect(screen.getByText('No history yet')).toBeTruthy();
  });

  it('AC3 a movement queued while offline shows as pending', async () => {
    await seed();
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    try {
      await open();
      fireEvent.click(await screen.findByRole('button', { name: 'Adjust quantity of Milk' }));
      fireEvent.click(await screen.findByRole('button', { name: 'Use one Milk' }));
      await waitFor(async () => {
        const db = await openHouseholdDb('h1');
        const n = await db.outbox.count();
        await db.close();
        expect(n).toBe(1);
      });
      await openItem();
      const row = (await screen.findByText('Waiting to sync')).closest('li') as HTMLElement;
      expect(within(row).getByText('Used')).toBeTruthy();
      expect(within(row).getByText('−1 pcs')).toBeTruthy();
    } finally {
      Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
    }
  });

  it('AC4 shows the newest page first and Show older adds the next rows', async () => {
    await seed(Array.from({ length: 25 }, (_, i) => mv(i + 1, { delta: i + 1, reason: 'added' })));
    await open();
    await openItem();
    const items = async () => (await screen.findAllByRole('listitem')).filter((r) => /Added/.test(r.textContent ?? ''));
    await waitFor(async () => expect(await items()).toHaveLength(20));
    expect((await items())[0]?.textContent).toMatch(/\+25 pcs/);
    fireEvent.click(screen.getByRole('button', { name: 'Show older' }));
    await waitFor(async () => expect(await items()).toHaveLength(25));
    expect(screen.queryByRole('button', { name: 'Show older' })).toBeNull();
  });

  it('is not shown for a new item', async () => {
    await seed();
    await open();
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    expect(await screen.findByRole('heading', { name: 'New item' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'History' })).toBeNull();
  });
});
