import type { Household, House as HouseRow, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { Shell } from '../app/Shell.tsx';
import { RequireModule } from '../app/RequireModule.tsx';
import { ApiProvider } from '../core/api/ApiProvider.tsx';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { AuthProvider } from '../core/auth/AuthProvider.tsx';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { writeLastHousehold } from '../core/auth/lastHousehold.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { House } from './House.tsx';

const household = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const houseRow = (id: string, name: string, over: Partial<HouseRow> = {}) =>
  ({ id, household_id: 'h1', name, address: null, build_year: null, notes: null, deleted_at: null, created_at: `2026-01-0${id.slice(-1)}T00:00:00Z`, ...over }) as HouseRow;

async function seed(houses: HouseRow[] = []) {
  const db = await openHouseholdDb('h1');
  await db.house.bulkPut(houses);
  await db.close();
}

async function renderHouse(hh = household()) {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household: hh, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household: hh, role: 'owner' }] };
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
            element: <RequireModule module="maintenance" />,
            children: [{ path: '/maintenance/house', element: <SyncProvider engine={sync}><House /></SyncProvider> }],
          },
        ],
      },
    ],
    { initialEntries: ['/maintenance/house'] },
  );
  render(
    <AuthProvider client={auth}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
  return { sync };
}

async function outbox() {
  const db = await openHouseholdDb('h1');
  const rows = await db.outbox.toArray();
  await db.close();
  return rows.map((r) => r.payload as { table: string; op: string; row_id: string; data?: Record<string, unknown> });
}

const type = (label: string, value: string) => fireEvent.change(screen.getByLabelText(label), { target: { value } });

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('MAINT-01: House screen', () => {
  it('AC1 no house yet: the form is empty and saving the first house queues one upsert', async () => {
    await seed();
    const { sync } = await renderHouse();
    expect(((await screen.findByLabelText('Name')) as HTMLInputElement).value).toBe('');
    type('Name', 'Home');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Home')).toBeTruthy();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'house', op: 'upsert' });
    await waitFor(() => expect(sync.kicks).toBe(1));
  });

  it('AC2 name, address, build year and notes are saved on the house', async () => {
    await seed();
    await renderHouse();
    await screen.findByLabelText('Name');
    type('Name', 'Home');
    type('Address', '1 Main St');
    type('Build year', '1987');
    type('Notes', 'Roof 2015');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('1 Main St · built 1987')).toBeTruthy();
    expect((await outbox())[0]!.data).toMatchObject({ name: 'Home', address: '1 Main St', build_year: 1987, notes: 'Roof 2015' });
  });

  it('AC3 two houses are both listed and another can be added', async () => {
    await seed([houseRow('a1', 'Main house'), houseRow('a2', 'Cabin')]);
    await renderHouse();
    expect(await screen.findByText('Main house')).toBeTruthy();
    expect(screen.getByText('Cabin')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'New house' }));
    type('Name', 'Flat');
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Flat')).toBeTruthy();
    expect(await outbox()).toHaveLength(1);
  });

  it('opening a house edits it in place', async () => {
    await seed([houseRow('a1', 'Main house')]);
    await renderHouse();
    fireEvent.click(await screen.findByText('Main house'));
    type('Name', 'Main home');
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Main home')).toBeTruthy();
    expect((await outbox())[0]).toMatchObject({ table: 'house', row_id: 'a1' });
  });

  it('a blank name and a bad year show an inline error and write nothing', async () => {
    await seed();
    await renderHouse();
    await screen.findByLabelText('Name');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Give the house a name')).toBeTruthy();
    type('Name', 'Home');
    type('Build year', '87');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Use a four-digit year')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('maintenance off: the screen is not reachable', async () => {
    await seed();
    await renderHouse(household({ module_maintenance: false }));
    await screen.findByText('home');
    expect(screen.queryByTestId('house')).toBeNull();
  });
});
