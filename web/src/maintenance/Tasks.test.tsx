import type { Asset, Household, MaintTask, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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
import { TaskDetail } from './TaskDetail.tsx';
import { TasksList } from './TasksList.tsx';

const household = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const asset = (id: string, name: string, over: Partial<Asset> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, name, kind: null, brand: null, model: null, serial: null, room: null, purchase_date: null,
    purchase_price: null, warranty_until: null, qr_code: null, notes: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as Asset;
const task = (id: string, title: string, over: Partial<MaintTask> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, asset_id: null, title, description: null, rrule: 'FREQ=MONTHLY;INTERVAL=3', next_due: '2027-03-12', assigned_to: null,
    season: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as MaintTask;

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

type Seed = { assets?: Asset[]; tasks?: MaintTask[] };
async function seed({ assets = [], tasks = [] }: Seed = {}) {
  const db = await openHouseholdDb('h1');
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
  setOnline(true);
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(async () => {
  cleanup();
  // Let in-flight Dexie reads of the unmounted screen finish before the next test deletes the database.
  await new Promise((resolve) => setTimeout(resolve, 50));
});

describe('MAINT-03: Tasks list (E2) and edit (E5)', () => {
  it('empty: the list offers the first task', async () => {
    await seed();
    await renderAt('/maintenance/tasks');
    expect(await screen.findByText('No tasks yet')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Add a task' })).toBeTruthy();
  });

  it('populated: rows show the asset chip and the schedule line, soonest first', async () => {
    await seed({ assets: [asset('a1', 'Boiler')], tasks: [task('t1', 'Descale', { asset_id: 'a1' }), task('t2', 'Gutters', { rrule: 'FREQ=YEARLY', next_due: '2027-01-02' })] });
    await renderAt('/maintenance/tasks');
    const rows = await screen.findAllByRole('listitem');
    expect(rows[0]!.textContent).toContain('Gutters');
    expect(rows[1]!.textContent).toContain('Descale');
    expect(rows[1]!.textContent).toContain('Boiler');
    expect(screen.getByText(/Every 3 months · next /)).toBeTruthy();
  });

  it('AC1 Monthly: saving queues a task with FREQ=MONTHLY and its detail shows the next date', async () => {
    await seed();
    const { sync } = await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    type('Title', 'Clean filter');
    expect((screen.getByRole('radio', { name: 'Monthly' }) as HTMLInputElement).checked).toBe(true);
    type('Next due', '2027-02-14');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByTestId('task-detail')).toBeTruthy();
    expect(screen.getByTestId('schedule-line').textContent).toMatch(/^Every month · next .*14|^Every month · next .*Feb/);
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'maint_task', op: 'upsert', data: { title: 'Clean filter', rrule: 'FREQ=MONTHLY', next_due: '2027-02-14' } });
    await waitFor(() => expect(sync.kicks).toBe(1));
  });

  it('every preset writes its own rule', async () => {
    const cases: [string, string][] = [['Weekly', 'FREQ=WEEKLY'], ['Every 3 months', 'FREQ=MONTHLY;INTERVAL=3'], ['Twice a year', 'FREQ=MONTHLY;INTERVAL=6'], ['Yearly', 'FREQ=YEARLY']];
    for (const [label, rrule] of cases) {
      await Dexie.delete('abodenestly-h1');
      await seed();
      await renderAt('/maintenance/tasks');
      fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
      type('Title', label);
      fireEvent.click(screen.getByRole('radio', { name: label }));
      expect(screen.getByText(/^Next: /)).toBeTruthy();
      fireEvent.click(screen.getByRole('button', { name: 'Save' }));
      await screen.findByTestId('task-detail');
      expect((await outbox())[0]!.data).toMatchObject({ rrule });
      cleanup();
      await new Promise((resolve) => setTimeout(resolve, 20));
    }
  });

  it('AC2 Custom: the interval and unit become the RRULE, and a bad interval is refused', async () => {
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    type('Title', 'Rotate mattress');
    fireEvent.click(screen.getByRole('radio', { name: 'Custom' }));
    type('Every', '0');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Use a whole number from 1 to 999')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
    type('Every', '6');
    type('Unit', 'WEEKLY');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await screen.findByTestId('task-detail');
    expect((await outbox())[0]!.data).toMatchObject({ rrule: 'FREQ=WEEKLY;INTERVAL=6' });
    expect(screen.getByTestId('schedule-line').textContent).toMatch(/^Every 6 weeks · next /);
  });

  it('a blank title is refused inline and writes nothing', async () => {
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Give the task a title')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('AC4 offline: the task is queued and the next date shows from the local rule', async () => {
    setOnline(false);
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    type('Title', 'Service boiler');
    fireEvent.click(screen.getByRole('radio', { name: 'Every 3 months' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByTestId('schedule-line')).toBeTruthy();
    expect(screen.getByTestId('schedule-line').textContent).toMatch(/^Every 3 months · next /);
    expect(await outbox()).toHaveLength(1);
  });

  it('maintenance off: the screen is not reachable', async () => {
    await seed();
    await renderAt('/maintenance/tasks', household({ module_maintenance: false }));
    await screen.findByText('home');
    expect(screen.queryByTestId('tasks')).toBeNull();
  });
});

describe('MAINT-03: Task detail (E3)', () => {
  it('AC3 a recurring task shows "Every … · next …", its asset link and description', async () => {
    await seed({ assets: [asset('a1', 'Boiler')], tasks: [task('t1', 'Descale', { asset_id: 'a1', description: 'Use the blue bottle' })] });
    await renderAt('/maintenance/tasks/t1');
    expect(await screen.findByRole('heading', { name: 'Descale' })).toBeTruthy();
    expect(screen.getByTestId('schedule-line').textContent).toMatch(/^Every 3 months · next .*(12|Mar)/);
    expect(screen.getByRole('link', { name: 'Boiler' }).getAttribute('href')).toBe('/maintenance/assets/a1');
    expect(screen.getByText('Use the blue bottle')).toBeTruthy();
  });

  it('edit: the sheet starts from the stored schedule and saves a patch', async () => {
    await seed({ tasks: [task('t1', 'Descale')] });
    await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    expect((screen.getByRole('radio', { name: 'Every 3 months' }) as HTMLInputElement).checked).toBe(true);
    expect((screen.getByLabelText('Next due') as HTMLInputElement).value).toBe('2027-03-12');
    fireEvent.click(screen.getByRole('radio', { name: 'Yearly' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.getByTestId('schedule-line').textContent).toMatch(/^Every year/));
    expect(await outbox()).toEqual([expect.objectContaining({ table: 'maint_task', row_id: 't1', data: expect.objectContaining({ rrule: 'FREQ=YEARLY' }) })]);
  });

  it('an unknown task says it is gone', async () => {
    await seed();
    await renderAt('/maintenance/tasks/zzz');
    expect(await screen.findByText('This task is not here any more.')).toBeTruthy();
  });
});
