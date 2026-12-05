import type { Household, Location, PantryItem, Profile, UnitConversion } from '@abodenestly/contract';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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

const house = () => ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const flour = () =>
  ({ id: 'e1', household_id: 'h1', name: 'Flour', location_id: 'p', category_id: null, quantity: 1000, unit: 'g', added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null }) as PantryItem;
const KG_G: UnitConversion = { household_id: 'h1', from_unit: 'kg', to_unit: 'g', factor: 1000 };

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
  act(() => {
    window.dispatchEvent(new Event(value ? 'online' : 'offline'));
  });
}

async function seed(conversions: UnitConversion[] = [], items: PantryItem[] = []) {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut([loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer'), loc('p', 'Pantry', 'pantry')]);
  await db.unit_conversion.bulkPut(conversions);
  await db.pantry_item.bulkPut(items);
  await db.close();
}

async function renderAt(path: string) {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household: house(), role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household: house(), role: 'owner' }] };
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
  return { auth, sync };
}

async function outboxCount() {
  const db = await openHouseholdDb('h1');
  const n = await db.outbox.count();
  await db.close();
  return n;
}

beforeEach(async () => {
  localStorage.clear();
  setOnline(true);
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('PANT-13: unit conversions (D4) and the converted figure (D2)', () => {
  it('AC1 defaults-only: the conversions list is empty and the caption invites one', async () => {
    await seed();
    await renderAt('/pantry/settings');
    const list = await screen.findByRole('list', { name: 'Unit conversions' });
    expect(within(list).queryAllByRole('button')).toHaveLength(0);
    expect(screen.getByText('Add a conversion like 1 kg = 1000 g to see amounts in another unit.')).toBeTruthy();
  });

  it('AC1 with no conversion an item shows only its own unit', async () => {
    await seed([], [flour()]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Flour/ }));
    expect((await screen.findByTestId('quantity')).textContent).toBe('1,000 g');
    expect(screen.queryByTestId('converted')).toBeNull();
  });

  it('AC2 saving 1 kg = 1000 g writes it straight to the server and the row reads 1 kg = 1000 g', async () => {
    await seed();
    const { auth, sync } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add conversion' }));
    fireEvent.change(await screen.findByLabelText('From unit (1 of)'), { target: { value: 'kg' } });
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '1000' } });
    fireEvent.change(screen.getByLabelText('To unit'), { target: { value: 'g' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const list = await screen.findByRole('list', { name: 'Unit conversions' });
    expect(await within(list).findByRole('button', { name: '1 kg = 1000 g' })).toBeTruthy();
    expect(auth.upsertUnitConversionCalls).toEqual([KG_G]);
    expect(screen.queryByText(/Add a conversion like/)).toBeNull();
    // Not an outbox write: /sync cannot carry a table with no id.
    expect(await outboxCount()).toBe(0);
    expect(sync.kicks).toBe(0);
  });

  it('AC3 an item in g also shows the kg figure when kg = 1000 g exists', async () => {
    await seed([KG_G], [flour()]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Flour/ }));
    expect((await screen.findByTestId('quantity')).textContent).toBe('1,000 g');
    expect((await screen.findByTestId('converted')).textContent).toBe('= 1 kg');
  });

  it('AC4 (changed by the decision on #365) offline the sheet says it needs a connection and Save stays off, writing nothing', async () => {
    await seed();
    const { auth } = await renderAt('/pantry/settings');
    setOnline(false);
    fireEvent.click(await screen.findByRole('button', { name: 'Add conversion' }));
    fireEvent.change(await screen.findByLabelText('From unit (1 of)'), { target: { value: 'kg' } });
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '1000' } });
    fireEvent.change(screen.getByLabelText('To unit'), { target: { value: 'g' } });
    expect(screen.getByText('Needs a connection to add a conversion')).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true);
    expect(auth.upsertUnitConversionCalls).toHaveLength(0);
    // The list stays readable offline.
    expect(screen.getByRole('list', { name: 'Unit conversions' })).toBeTruthy();
    setOnline(true);
    await waitFor(() => expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(false));
  });

  it('a server failure keeps the sheet open, says so and writes nothing locally', async () => {
    await seed();
    const { auth } = await renderAt('/pantry/settings');
    auth.upsertUnitConversionError = { code: 'network' };
    fireEvent.click(await screen.findByRole('button', { name: 'Add conversion' }));
    fireEvent.change(await screen.findByLabelText('From unit (1 of)'), { target: { value: 'kg' } });
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '1000' } });
    fireEvent.change(screen.getByLabelText('To unit'), { target: { value: 'g' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Could not save the conversion. Try again.')).toBeTruthy();
    expect(within(screen.getByRole('list', { name: 'Unit conversions' })).queryAllByRole('button')).toHaveLength(0);
  });

  it('the sheet validates: the same unit twice and a bad factor disable Save with the message', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add conversion' }));
    const save = screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);
    fireEvent.change(await screen.findByLabelText('From unit (1 of)'), { target: { value: 'kg' } });
    fireEvent.change(screen.getByLabelText('To unit'), { target: { value: 'KG' } });
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '2' } });
    expect(await screen.findByText('Choose two different units')).toBeTruthy();
    expect(save.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText('To unit'), { target: { value: 'g' } });
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '0' } });
    expect(await screen.findByText('Enter a number above 0')).toBeTruthy();
    expect(save.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '1000' } });
    expect(save.disabled).toBe(false);
  });

  it('a row opens its sheet with the units fixed, and saving a new factor replaces it', async () => {
    await seed([KG_G]);
    const { auth } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: '1 kg = 1000 g' }));
    expect((await screen.findByLabelText('From unit (1 of)') as HTMLInputElement).readOnly).toBe(true);
    fireEvent.change(screen.getByLabelText('Equals'), { target: { value: '999,5' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByRole('button', { name: '1 kg = 999.5 g' })).toBeTruthy();
    expect(auth.upsertUnitConversionCalls).toEqual([{ ...KG_G, factor: 999.5 }]);
  });

  it('changing a saved factor to 0 shows the message at once and ties it to the field', async () => {
    await seed([KG_G]);
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: '1 kg = 1000 g' }));
    fireEvent.change(await screen.findByLabelText('Equals'), { target: { value: '0' } });
    const message = await screen.findByText('Enter a number above 0');
    expect(screen.getByLabelText('Equals').getAttribute('aria-describedby')).toBe(message.id);
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true);
  });
});
