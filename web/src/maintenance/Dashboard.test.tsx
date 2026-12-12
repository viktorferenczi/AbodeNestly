import type { Asset, Contractor, Household, MaintTask, Profile } from '@abodenestly/contract';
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
import { Dashboard } from './Dashboard.tsx';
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

type Seed = { contractors?: Contractor[]; tasks?: MaintTask[]; assets?: Asset[] };
async function seed({ contractors = [], tasks = [], assets = [] }: Seed = {}) {
  const db = await openHouseholdDb('h1');
  await db.contractor.bulkPut(contractors);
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
              { path: '/maintenance', element: <SyncProvider engine={sync}><Dashboard /></SyncProvider> },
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

const iso = (d: Date) => d.toISOString().slice(0, 10);
const swipeRight = (el: HTMLElement) => {
  fireEvent.pointerDown(el, { clientX: 100 });
  fireEvent.pointerMove(el, { clientX: 300 });
  fireEvent.pointerUp(el, { clientX: 300 });
};

describe('MAINT-07: maintenance dashboard', () => {
  it('AC4 no tasks and no assets shows the first-run prompt', async () => {
    await seed();
    await renderAt('/maintenance');
    expect(await screen.findByText('Add your first asset or task')).toBeTruthy();
    expect(screen.getByTestId('maintenance-dashboard').dataset.state).toBe('empty');
  });

  it('AC3 tasks with nothing due this month show the nothing-due state', async () => {
    await seed({ tasks: [task('t1', 'Service boiler', { next_due: '2099-01-01' })] });
    await renderAt('/maintenance');
    expect(await screen.findByTestId('nothing-due')).toBeTruthy();
    expect(screen.getByRole('list', { name: 'Upcoming' })).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Overdue' })).toBeNull();
  });

  it('AC1/AC2 a late task is Overdue and a task due today is Due this month', async () => {
    await seed({ tasks: [task('t1', 'Late job', { next_due: '2000-01-01' }), task('t2', 'Today job', { next_due: iso(new Date()) })] });
    await renderAt('/maintenance');
    const overdue = await screen.findByRole('list', { name: 'Overdue' });
    expect(overdue.textContent).toContain('Late job');
    expect(screen.getByText('Overdue (1)')).toBeTruthy();
    expect(screen.getByRole('list', { name: 'Due this month' }).textContent).toContain('Today job');
  });

  it('AC5 offline the sections still render from local tasks', async () => {
    setOnline(false);
    await seed({ tasks: [task('t1', 'Late job', { next_due: '2000-01-01' })] });
    await renderAt('/maintenance');
    expect((await screen.findByRole('list', { name: 'Overdue' })).textContent).toContain('Late job');
  });

  it('tapping a row opens the task', async () => {
    await seed({ tasks: [task('t1', 'Late job', { next_due: '2000-01-01' })] });
    const { router } = await renderAt('/maintenance');
    fireEvent.click(await screen.findByText('Late job'));
    await waitFor(() => expect(router.state.location.pathname).toBe('/maintenance/tasks/t1'));
  });

  it('swiping right (or Done) opens the mark-done sheet', async () => {
    await seed({ tasks: [task('t1', 'Late job', { next_due: '2000-01-01' })] });
    await renderAt('/maintenance');
    const row = (await screen.findByText('Late job')).closest('li')!;
    swipeRight(row.firstElementChild as HTMLElement);
    expect(await screen.findByRole('dialog')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Save' })).toBeTruthy();
  });

  it('the Done button opens the mark-done sheet', async () => {
    await seed({ tasks: [task('t1', 'Late job', { next_due: '2000-01-01' })] });
    await renderAt('/maintenance');
    fireEvent.click(await screen.findByRole('button', { name: 'Mark Late job done' }));
    expect(await screen.findByRole('dialog')).toBeTruthy();
  });
});
