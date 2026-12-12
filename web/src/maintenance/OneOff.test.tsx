import type { Household, MaintTask, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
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

describe('MAINT-04: one-off tasks', () => {
  it('One-off is offered after Custom, and choosing it relabels the date and hides the next-date hint', async () => {
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    const labels = screen.getAllByRole('radio').map((r) => r.parentElement?.textContent);
    expect(labels.slice(-2)).toEqual(['Custom', 'One-off']);
    expect(screen.getByLabelText('Next due')).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: 'One-off' }));
    expect(screen.getByLabelText('Due date')).toBeTruthy();
    expect(screen.queryByText(/^Next: /)).toBeNull();
  });

  it('AC1 saving a one-off queues rrule null with the chosen date', async () => {
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    type('Title', 'Fix fence');
    fireEvent.click(screen.getByRole('radio', { name: 'One-off' }));
    type('Due date', '2027-02-03');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await screen.findByTestId('task-detail');
    expect((await outbox())[0]).toMatchObject({ table: 'maint_task', op: 'upsert', data: { title: 'Fix fence', rrule: null, next_due: '2027-02-03' } });
  });

  it('AC2 the detail shows the one-off state and no repeating line', async () => {
    await seed({ tasks: [task('t1', 'Fix fence', { rrule: null, next_due: '2027-02-03' })] });
    await renderAt('/maintenance/tasks/t1');
    const line = await screen.findByTestId('schedule-line');
    expect(line.textContent).toMatch(/^One-off · due /);
    expect(line.textContent).not.toMatch(/Every|next/);
  });

  it('AC2 editing a one-off starts on One-off with its date', async () => {
    await seed({ tasks: [task('t1', 'Fix fence', { rrule: null, next_due: '2027-02-03' })] });
    await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    expect((screen.getByRole('radio', { name: 'One-off' }) as HTMLInputElement).checked).toBe(true);
    expect((screen.getByLabelText('Due date') as HTMLInputElement).value).toBe('2027-02-03');
  });

  it('the list shows the one-off line', async () => {
    await seed({ tasks: [task('t1', 'Fix fence', { rrule: null, next_due: '2027-02-03' })] });
    await renderAt('/maintenance/tasks');
    expect(await screen.findByText(/One-off · due /)).toBeTruthy();
  });

  it('AC4 offline: the one-off is queued', async () => {
    setOnline(false);
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    type('Title', 'Fix fence');
    fireEvent.click(screen.getByRole('radio', { name: 'One-off' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect((await screen.findByTestId('schedule-line')).textContent).toMatch(/^One-off · due /);
    expect(await outbox()).toHaveLength(1);
  });
});
