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
import { writeMembersCache } from '../core/membersCache.ts';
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
  writeMembersCache('h1', [
    { member: { user_id: 'u1', household_id: 'h1', role: 'owner' }, profile: { display_name: 'Ada Lovelace', avatar_path: null } },
    { member: { user_id: 'u2', household_id: 'h1', role: 'member' }, profile: { display_name: 'Bo Chen', avatar_path: null } },
  ] as never);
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

describe('MAINT-15: assignee', () => {
  it('AC1 picking a member queues assigned_to and shows their avatar on the task', async () => {
    await seed();
    await renderAt('/maintenance/tasks');
    fireEvent.click(await screen.findByRole('button', { name: 'New task' }));
    type('Title', 'Bleed radiators');
    type('Assignee', 'u2');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const tag = await screen.findByTestId('assignee');
    expect(tag.textContent).toContain('BC');
    expect(tag.textContent).toContain('Bo Chen');
    expect(screen.getByTestId('reminder-note').textContent).toBe('The reminder goes only to Bo Chen.');
    expect((await outbox())[0]).toMatchObject({ table: 'maint_task', data: { assigned_to: 'u2' } });
  });

  it('AC2 clearing the assignee writes null', async () => {
    await seed({ tasks: [task('t1', 'Bleed radiators', { assigned_to: 'u2' })] });
    await renderAt('/maintenance/tasks/t1');
    await screen.findByTestId('assignee');
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    expect((screen.getByLabelText('Assignee') as HTMLSelectElement).value).toBe('u2');
    type('Assignee', '');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByTestId('assignee')).toBeNull());
    expect(screen.getByTestId('reminder-note').textContent).toBe('The reminder goes to everyone in the household.');
    expect((await outbox()).at(-1)).toMatchObject({ data: { assigned_to: null } });
  });

  it('AC4 offline the assignment is queued', async () => {
    setOnline(false);
    await seed({ tasks: [task('t1', 'Bleed radiators')] });
    await renderAt('/maintenance/tasks/t1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    type('Assignee', 'u1');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect((await screen.findByTestId('assignee')).textContent).toContain('Me');
    expect(await outbox()).toEqual([expect.objectContaining({ table: 'maint_task', op: 'upsert', row_id: 't1', data: expect.objectContaining({ assigned_to: 'u1' }) })]);
  });

  it('the task list shows the assignee initials', async () => {
    await seed({ tasks: [task('t1', 'Bleed radiators', { assigned_to: 'u2' })] });
    await renderAt('/maintenance/tasks');
    expect((await screen.findByRole('list', { name: 'Tasks' })).textContent).toContain('BC');
  });
});
