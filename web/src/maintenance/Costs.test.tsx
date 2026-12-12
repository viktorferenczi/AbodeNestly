import type { Asset, Household, MaintLog, Profile } from '@abodenestly/contract';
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
import { Costs } from './Costs.tsx';

const household = () => ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true }) as Household;
const log = (id: string, done_at: string, cost: number | null, over: Partial<MaintLog> = {}) =>
  ({ id, household_id: 'h1', task_id: 't1', asset_id: null, done_at, done_by: null, contractor_id: null, cost, notes: null, deleted_at: null, created_at: 'x', updated_at: 'x', sync_seq: 1, ...over }) as MaintLog;

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

async function seed(logs: MaintLog[] = [], assets: Asset[] = []) {
  const db = await openHouseholdDb('h1');
  await db.maint_log.bulkPut(logs);
  await db.asset.bulkPut(assets);
  await db.close();
}

async function renderAt(path: string) {
  const hh = household();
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
          { element: <RequireModule module="maintenance" />, children: [{ path: '/maintenance/reports', element: <SyncProvider engine={sync}><Costs /></SyncProvider> }] },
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
  return { api, router };
}

beforeEach(async () => {
  setOnline(true);
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(async () => {
  cleanup();
  await new Promise((resolve) => setTimeout(resolve, 50));
});

const thisYear = new Date().getFullYear();

describe('MAINT-10: cost report (E15)', () => {
  it('AC1 with no costs it shows the no-data state', async () => {
    await seed([log('1', `${thisYear}-02-01`, null)]);
    await renderAt('/maintenance/reports');
    expect(await screen.findByText('No costs in this year')).toBeTruthy();
    expect(screen.getByTestId('costs').dataset.state).toBe('no-data');
  });

  it('AC2 the total and a row per asset for the year', async () => {
    await seed(
      [log('1', `${thisYear}-01-10`, 120.5, { asset_id: 'a1' }), log('2', `${thisYear}-03-02`, 30, { asset_id: 'a1' }), log('3', `${thisYear}-03-05`, 49.9, { asset_id: 'a2' }), log('4', `${thisYear}-03-06`, 10)],
      [{ id: 'a1', household_id: 'h1', name: 'Boiler', deleted_at: null } as Asset, { id: 'a2', household_id: 'h1', name: 'Washer', deleted_at: null } as Asset],
    );
    await renderAt('/maintenance/reports');
    expect((await screen.findByTestId('costs-total')).textContent).toMatch(/210[.,]40/);
    const rows = screen.getAllByTestId('cost-asset').map((r) => r.textContent ?? '');
    expect(rows).toHaveLength(3);
    expect(rows[0]).toMatch(/Boiler.*150[.,]50/);
    expect(rows[1]).toMatch(/Washer.*49[.,]90/);
    expect(rows[2]).toMatch(/No asset.*10/);
  });

  it('AC3 each month shows the sum of that month', async () => {
    await seed([log('1', `${thisYear}-01-10`, 120.5), log('2', `${thisYear}-01-20`, 30), log('3', `${thisYear}-03-05`, 49.9)]);
    await renderAt('/maintenance/reports');
    const months = await screen.findAllByTestId('cost-month');
    expect(months).toHaveLength(12);
    expect(months[0]?.textContent).toMatch(/150[.,]50/);
    expect(months[1]?.textContent).toMatch(/0[.,]00/);
    expect(months[2]?.textContent).toMatch(/49[.,]90/);
  });

  it('AC4 offline, changing the year recomputes from the local logs', async () => {
    setOnline(false);
    await seed([log('1', `${thisYear}-01-10`, 100), log('2', `${thisYear - 1}-06-10`, 40)]);
    await renderAt('/maintenance/reports');
    expect((await screen.findByTestId('costs-total')).textContent).toMatch(/100[.,]00/);
    fireEvent.change(screen.getByLabelText('Year'), { target: { value: String(thisYear - 1) } });
    expect((await screen.findByTestId('costs-total')).textContent).toMatch(/40[.,]00/);
    expect(within(screen.getByLabelText('Year')).getAllByRole('option').map((o) => o.textContent)).toEqual([String(thisYear), String(thisYear - 1)]);
  });
});
