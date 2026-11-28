import type { Household, Location, Profile } from '@abodenestly/contract';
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
import { PantryOverview } from './PantryOverview.tsx';
import { PantrySettings } from './PantrySettings.tsx';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const defaults = () => [loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer'), loc('p', 'Pantry', 'pantry')];

async function seed(locations: Location[] = defaults()) {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut(locations);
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

async function outbox() {
  const db = await openHouseholdDb('h1');
  const rows = await db.outbox.toArray();
  await db.close();
  return rows.map((r) => r.payload as { table: string; op: string; row_id: string; data?: Record<string, unknown> });
}

const segmentNames = () => within(screen.getByRole('radiogroup', { name: 'Location' })).getAllByRole('radio').map((r) => r.textContent);
const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('PANT-01: Pantry settings (D4)', () => {
  it('AC1 defaults-only shows Fridge, Freezer and Pantry in order, with the add-a-place caption', async () => {
    await seed();
    await renderAt('/pantry/settings');
    expect(await screen.findByRole('heading', { name: 'Pantry settings' })).toBeTruthy();
    const list = screen.getByRole('list', { name: 'Locations' });
    expect(within(list).getAllByRole('button').map((b) => b.textContent)).toEqual(['Fridge', 'Freezer', 'Pantry']);
    expect(screen.getByText('Add a place like the garage shelf or the wine fridge.')).toBeTruthy();
    expect(within(screen.getByTestId('pantry-settings')).getByRole('link', { name: 'Pantry' }).getAttribute('href')).toBe('/pantry');
  });

  it('AC2 + adds Garage shelf as kind Other: custom state, no caption, one upsert, and the D1 segment lists it', async () => {
    await seed();
    const { sync, router } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add location' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Garage shelf' } });
    expect((screen.getByLabelText('Kind') as HTMLSelectElement).value).toBe('other');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByRole('button', { name: /^Garage shelf/ })).toBeTruthy();
    expect(screen.queryByText(/Add a place like/)).toBeNull();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'location', op: 'upsert', data: { name: 'Garage shelf', kind: 'other' } });
    await waitFor(() => expect(sync.kicks).toBe(1));
    await router.navigate('/pantry');
    await screen.findByRole('radiogroup', { name: 'Location' });
    await waitFor(() => expect(segmentNames()).toEqual(['All', 'Fridge', 'Freezer', 'Pantry', 'Garage shelf']));
  });

  it('AC3 renaming Fridge to Big fridge changes the row and the segment, and queues only name', async () => {
    await seed();
    const { router } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Fridge' }));
    expect(screen.queryByLabelText('Kind')).toBeNull();
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Big fridge' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByRole('button', { name: /^Big fridge/ })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Fridge' })).toBeNull();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'location', row_id: 'f', data: { name: 'Big fridge' } });
    expect(Object.keys(out[0]!.data!)).toEqual(['name']);
    await router.navigate('/pantry');
    await screen.findByRole('radiogroup', { name: 'Location' });
    await waitFor(() => expect(segmentNames()).toEqual(['All', 'Big fridge', 'Freezer', 'Pantry']));
  });

  it('pressing Enter on an untouched empty name shows "Enter a name" and writes nothing', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add location' }));
    const name = await screen.findByLabelText('Name');
    expect(screen.queryByText('Enter a name')).toBeNull();
    fireEvent.submit(name.closest('form')!);
    expect(await screen.findByText('Enter a name')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('saving an unchanged rename writes nothing, kicks nothing and closes the sheet', async () => {
    await seed();
    const { sync } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Fridge' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByLabelText('Name')).toBeNull());
    expect(await outbox()).toHaveLength(0);
    expect(sync.kicks).toBe(0);
  });

  it('Tab from Name reaches the Kind select in the new-location sheet while Save is disabled', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add location' }));
    const name = await screen.findByLabelText('Name');
    name.focus();
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true);
    const dialog = screen.getByRole('dialog');
    const focusable = Array.from(dialog.querySelectorAll<HTMLElement>('a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled])'));
    expect(focusable).toContain(screen.getByLabelText('Kind'));
    // Tab wraps within the sheet: from the last focusable it goes to the first, so Kind must not be skipped.
    const select = screen.getByLabelText('Kind');
    select.focus();
    fireEvent.keyDown(select, { key: 'Tab' });
    expect(document.activeElement).toBe(focusable[0]);
    expect(focusable[focusable.length - 1]).toBe(select);
  });

  it('empty and duplicate names show an inline error, disable Save and write nothing', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add location' }));
    const name = await screen.findByLabelText('Name');
    const save = screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);
    fireEvent.change(name, { target: { value: '   ' } });
    expect(await screen.findByText('Enter a name')).toBeTruthy();
    expect(save.disabled).toBe(true);
    fireEvent.change(name, { target: { value: 'freezer' } });
    expect(await screen.findByText('You already have a location called freezer')).toBeTruthy();
    expect(save.disabled).toBe(true);
    fireEvent.click(save);
    expect(await outbox()).toHaveLength(0);
  });

  it('module off redirects away and does not throw', async () => {
    await seed();
    const { router } = await renderAt('/pantry/settings', house({ module_pantry: false }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/'));
    expect(screen.queryByTestId('pantry-settings')).toBeNull();
  });
});

describe('PANT-01: Pantry overview (D1) location segment', () => {
  it('shows All plus the locations, the empty state, and a Settings link', async () => {
    await seed();
    await renderAt('/pantry');
    await screen.findByRole('radiogroup', { name: 'Location' });
    expect(segmentNames()).toEqual(['All', 'Fridge', 'Freezer', 'Pantry']);
    expect(screen.getByText("Add what's in your fridge")).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Settings' }).getAttribute('href')).toBe('/pantry/settings');
    expect(screen.getByRole('radio', { name: 'All' }).getAttribute('aria-checked')).toBe('true');
  });

  it('picking a segment updates ?location= and a reload with it keeps the selection', async () => {
    await seed();
    const { router } = await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('radio', { name: 'Freezer' }));
    await waitFor(() => expect(router.state.location.search).toBe('?location=z'));
    expect(screen.getByRole('radio', { name: 'Freezer' }).getAttribute('aria-checked')).toBe('true');
    fireEvent.click(screen.getByRole('radio', { name: 'All' }));
    await waitFor(() => expect(router.state.location.search).toBe(''));
    cleanup();
    await renderAt('/pantry?location=p');
    expect((await screen.findByRole('radio', { name: 'Pantry' })).getAttribute('aria-checked')).toBe('true');
  });

  it('arrow keys move and select with a roving tabindex; Home and End jump to the ends', async () => {
    await seed();
    const { router } = await renderAt('/pantry');
    const all = await screen.findByRole('radio', { name: 'All' });
    const tabIndexes = () => within(screen.getByRole('radiogroup', { name: 'Location' })).getAllByRole('radio').map((r) => r.tabIndex);
    expect(tabIndexes()).toEqual([0, -1, -1, -1]);
    all.focus();
    fireEvent.keyDown(all, { key: 'ArrowRight' });
    await waitFor(() => expect(router.state.location.search).toBe('?location=f'));
    const fridge = screen.getByRole('radio', { name: 'Fridge' });
    expect(document.activeElement).toBe(fridge);
    expect(tabIndexes()).toEqual([-1, 0, -1, -1]);
    fireEvent.keyDown(fridge, { key: 'ArrowLeft' });
    await waitFor(() => expect(router.state.location.search).toBe(''));
    expect(document.activeElement).toBe(screen.getByRole('radio', { name: 'All' }));
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowLeft' });
    await waitFor(() => expect(router.state.location.search).toBe('?location=p'));
    fireEvent.keyDown(document.activeElement!, { key: 'Home' });
    await waitFor(() => expect(router.state.location.search).toBe(''));
    fireEvent.keyDown(document.activeElement!, { key: 'End' });
    await waitFor(() => expect(router.state.location.search).toBe('?location=p'));
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowDown' });
    await waitFor(() => expect(router.state.location.search).toBe(''));
  });

  it('an unknown location id falls back to All', async () => {
    await seed();
    await renderAt('/pantry?location=nope');
    expect((await screen.findByRole('radio', { name: 'All' })).getAttribute('aria-checked')).toBe('true');
  });

  it('module off redirects away and does not throw', async () => {
    await seed();
    const { router } = await renderAt('/pantry', house({ module_pantry: false }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/'));
    await wait(20);
    expect(screen.queryByTestId('pantry')).toBeNull();
  });
});
