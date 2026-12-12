import type { Asset, Contractor, Household, MaintLog, MaintTask, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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
import { LogDetail } from './LogDetail.tsx';
import { LogList } from './LogList.tsx';
import { TaskDetail } from './TaskDetail.tsx';
import { TasksList } from './TasksList.tsx';


let puts: string[];
vi.mock('../core/api/apiClient.ts', async (orig) => ({
  ...(await orig<typeof import('../core/api/apiClient.ts')>()),
  uploadToSignedUrl: (url: string) => {
    puts.push(url);
    return Promise.resolve({ ok: true, value: null });
  },
}));

const household = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const task = (id: string, title: string, over: Partial<MaintTask> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, asset_id: null, title, description: null, rrule: 'FREQ=MONTHLY;INTERVAL=3', next_due: '2027-03-12', assigned_to: null,
    season: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as MaintTask;

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

type Seed = { contractors?: Contractor[]; tasks?: MaintTask[]; logs?: MaintLog[]; assets?: Asset[] };
async function seed({ contractors = [], tasks = [], logs = [], assets = [] }: Seed = {}) {
  const db = await openHouseholdDb('h1');
  await db.contractor.bulkPut(contractors);
  await db.maint_log.bulkPut(logs);
  await db.asset.bulkPut(assets);
  await db.maint_task.bulkPut(tasks);
  await db.close();
}

async function renderAt(path: string, hh = household()) {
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
            children: [
              { path: '/maintenance/tasks', element: <SyncProvider engine={sync}><TasksList /></SyncProvider> },
              { path: '/maintenance/log', element: <SyncProvider engine={sync}><LogList /></SyncProvider> },
              { path: '/maintenance/log/:id', element: <SyncProvider engine={sync}><LogDetail /></SyncProvider> },
              { path: '/maintenance/tasks/:id', element: <SyncProvider engine={sync}><TaskDetail /></SyncProvider> },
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
  return { api, sync, router };
}

async function outbox() {
  const db = await openHouseholdDb('h1');
  const rows = await db.outbox.toArray();
  await db.close();
  return rows.map((r) => r.payload as { table: string; op: string; row_id: string; data?: Record<string, unknown> });
}

const type = (label: string, value: string) => fireEvent.change(screen.getByLabelText(label), { target: { value } });

beforeEach(async () => {
  puts = [];
  setOnline(true);
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(async () => {
  cleanup();
  // Let in-flight Dexie reads of the unmounted screen finish before the next test deletes the database.
  await new Promise((resolve) => setTimeout(resolve, 50));
});

const log = (id: string, over: Partial<MaintLog> = {}) =>
  ({ id, household_id: 'h1', task_id: 't1', asset_id: null, done_at: '2026-11-02', done_by: 'u1', contractor_id: null, cost: 20, notes: 'old notes', deleted_at: null, created_at: '2026-11-02T10:00:00Z', updated_at: '2026-11-02T10:00:00Z', sync_seq: 1, ...over }) as MaintLog;

describe('MAINT-06: log', () => {
  it('AC1 no entries shows the empty state', async () => {
    await seed();
    await renderAt('/maintenance/log');
    expect(await screen.findByText('No entries yet')).toBeTruthy();
  });

  it('AC2 each row shows the date, task, asset, cost and who', async () => {
    await seed({
      tasks: [task('t1', 'Service boiler')],
      assets: [{ id: 'a1', household_id: 'h1', name: 'Boiler', deleted_at: null } as Asset],
      logs: [log('l1', { asset_id: 'a1' }), log('l2', { done_at: '2026-12-01', cost: null, done_by: null })],
    });
    await renderAt('/maintenance/log');
    const rows = await screen.findAllByRole('listitem');
    expect(rows).toHaveLength(2);
    expect(rows[0]?.textContent).toContain('Service boiler');
    expect(rows[1]?.textContent).toMatch(/Service boiler.*Boiler.*20.*Nov.*Me/);
  });

  it('filters by year', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')], logs: [log('l1', { done_at: '2025-05-01' }), log('l2')] });
    await renderAt('/maintenance/log');
    await screen.findAllByRole('listitem');
    fireEvent.change(screen.getByLabelText('Year'), { target: { value: '2025' } });
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
  });

  it('AC3 changing the cost on the detail shows the new cost on the list', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')], logs: [log('l1')] });
    const { router } = await renderAt('/maintenance/log/l1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    type('Cost', '35.50');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.getByTestId('log-detail').textContent).toMatch(/35[.,]50/));
    await router.navigate('/maintenance/log');
    expect((await screen.findByRole('listitem')).textContent).toMatch(/35[.,]50/);
  });

  it('AC5 offline an edited note is queued', async () => {
    setOnline(false);
    await seed({ tasks: [task('t1', 'Service boiler')], logs: [log('l1')] });
    await renderAt('/maintenance/log/l1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    type('Notes', 'flushed');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('flushed')).toBeTruthy();
    expect(await outbox()).toEqual([expect.objectContaining({ table: 'maint_log', op: 'upsert', row_id: 'l1', data: expect.objectContaining({ notes: 'flushed' }) })]);
  });

  it('AC4 Delete shows Undo; Undo writes nothing', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')], logs: [log('l1')] });
    await renderAt('/maintenance/log/l1');
    fireEvent.click(await screen.findByRole('button', { name: 'Delete entry' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Undo' }));
    expect(screen.queryByRole('button', { name: 'Undo' })).toBeNull();
    expect(await outbox()).toEqual([]);
  });

  it('AC4 leaving the screen during the undo window writes the soft delete', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')], logs: [log('l1')] });
    const { router } = await renderAt('/maintenance/log/l1');
    fireEvent.click(await screen.findByRole('button', { name: 'Delete entry' }));
    await screen.findByRole('button', { name: 'Undo' });
    await router.navigate('/');
    await waitFor(async () => expect((await outbox()).map((o) => `${o.table}:${o.op}`)).toEqual(['maint_log:delete']));
  });

  it('an unknown entry says it is gone', async () => {
    await seed();
    await renderAt('/maintenance/log/zzz');
    expect(await screen.findByText('This entry is not here any more.')).toBeTruthy();
  });
});
