import type { Contractor, Household, MaintTask, Profile } from '@abodenestly/contract';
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

type Seed = { contractors?: Contractor[]; tasks?: MaintTask[] };
async function seed({ contractors = [], tasks = [] }: Seed = {}) {
  const db = await openHouseholdDb('h1');
  await db.contractor.bulkPut(contractors);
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

describe('MAINT-05: mark done sheet', () => {
  it('AC1 opens on today and on me', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')] });
    await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Mark done' }));
    const today = new Date();
    const iso = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
    expect((screen.getByLabelText('Date') as HTMLInputElement).value).toBe(iso);
    const who = screen.getByLabelText('Done by') as HTMLSelectElement;
    expect(who.value).toBe('u1');
    expect(who.selectedOptions[0]?.textContent).toBe('Me');
  });

  it('AC2 saving online sends contractor, cost and notes and shows the new next due', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')], contractors: [{ id: 'c1', household_id: 'h1', name: 'Heat Co', deleted_at: null } as Contractor] });
    const { api } = await renderAt('/maintenance/tasks/t1');
    api.doneTaskResult = {
      ok: true,
      value: {
        log: { id: 'srv1', household_id: 'h1', task_id: 't1', asset_id: null, done_at: '2026-12-11', done_by: 'u1', contractor_id: 'c1', cost: 49.9, notes: 'flushed', deleted_at: null, created_at: 'x', updated_at: 'x', sync_seq: 5 },
        task: task('t1', 'Service boiler', { next_due: '2027-06-12', sync_seq: 6 }),
      },
    } as never;
    fireEvent.click(await screen.findByRole('button', { name: 'Mark done' }));
    await screen.findByRole('option', { name: 'Heat Co' });
    type('Contractor', 'c1');
    type('Cost', '49.90');
    type('Notes', 'flushed');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect((await screen.findByTestId('next-due')).textContent).toMatch(/^Next due: .*2027/);
    expect(api.doneTaskCalls[0]?.body).toMatchObject({ contractor_id: 'c1', cost: 49.9, notes: 'flushed', done_by: 'u1' });
    expect(await outbox()).toEqual([]);
  });

  it('AC5 shows saving and disables Save while the request is in flight', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')] });
    const { api } = await renderAt('/maintenance/tasks/t1');
    let release: (v: never) => void = () => {};
    api.doneTask = () => new Promise((resolve) => { release = resolve as never; });
    fireEvent.click(await screen.findByRole('button', { name: 'Mark done' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.getByTestId('saving').textContent).toBe('Saving…'));
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true);
    release({ ok: false, error: { code: 'validation' } } as never);
    expect(await screen.findByText(/The server refused those details/)).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(false);
  });

  it('AC3 offline the sheet says it is queued and shows the locally rolled next due', async () => {
    setOnline(false);
    await seed({ tasks: [task('t1', 'Service boiler')] });
    const { api } = await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Mark done' }));
    expect(screen.getByTestId('offline-hint')).toBeTruthy();
    type('Date', '2026-12-11');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect((await screen.findByTestId('offline-queued')).textContent).toMatch(/sync when you are online/);
    expect(screen.getByTestId('next-due').textContent).toMatch(/^Next due: /);
    expect(api.doneTaskCalls).toEqual([]);
    expect((await outbox()).map((o) => `${o.table}:${o.op}`)).toEqual(['maint_log:upsert', 'maint_task:upsert']);
  });

  it('AC4 a photo added offline waits while the log is queued', async () => {
    setOnline(false);
    await seed({ tasks: [task('t1', 'Service boiler')] });
    const { api } = await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Mark done' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await screen.findByTestId('offline-queued');
    fireEvent.change(screen.getByTestId('attachments.photo'), { target: { files: [new File(['x'], 'p.jpg', { type: 'image/jpeg' })] } });
    await waitFor(() => expect(screen.getByTestId('attachments.queued')).toBeTruthy());
    expect(api.signAttachmentCalls).toEqual([]);
    expect(puts).toEqual([]);
  });

  it('an invalid cost is flagged and nothing is sent', async () => {
    await seed({ tasks: [task('t1', 'Service boiler')] });
    const { api } = await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Mark done' }));
    type('Cost', 'abc');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Use an amount like 49.90')).toBeTruthy();
    expect(api.doneTaskCalls).toEqual([]);
  });
});
