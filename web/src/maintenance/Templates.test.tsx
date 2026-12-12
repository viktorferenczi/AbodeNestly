import type { House, Household, MaintTask, Profile } from '@abodenestly/contract';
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
import { openHouseholdDb, type TemplateCacheRow } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { Templates } from './Templates.tsx';

const household = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

const tpl = (id: string, name: string, over: Partial<TemplateCacheRow> = {}): TemplateCacheRow => ({ id, household_id: null, name, season: null, items: [], ...over });
const item = (id: string, templateId: string, title: string) => ({ id, household_id: null, template_id: templateId, title, rrule: null });
const houseRow = (id: string, name: string) => ({ id, household_id: 'h1', name, deleted_at: null }) as House;
const createdTask = (id: string, title: string) => ({ id, household_id: 'h1', house_id: null, title, deleted_at: null }) as MaintTask;

const SPRING = tpl('g1', 'Spring jobs', { season: 'spring', items: [item('i1', 'g1', 'Clean gutters'), item('i2', 'g1', 'Check roof')] });
const MINE = tpl('m1', 'Mine', { household_id: 'h1', items: [{ ...item('i3', 'm1', 'Bleed radiators'), household_id: 'h1' }] });

async function seed(opts: { houses?: House[]; cache?: TemplateCacheRow[] } = {}) {
  const db = await openHouseholdDb('h1');
  await db.house.bulkPut(opts.houses ?? []);
  await db.template_cache.bulkPut(opts.cache ?? []);
  await db.close();
}

async function renderAt(path: string, templates: TemplateCacheRow[], hh = household()) {
  const api = new FakeApiClient();
  api.fetchTemplatesResult = { ok: true, value: templates };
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
              { path: '/maintenance/templates', element: <SyncProvider engine={sync}><Templates /></SyncProvider> },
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

describe('MAINT-12: Checklist templates (E14)', () => {
  it('AC1 global-only: seasonal checklists are listed and the household section invites a first one', async () => {
    await renderAt('/maintenance/templates', [SPRING]);
    const list = await screen.findByRole('list', { name: 'Seasonal checklists' });
    expect(within(list).getByText('Spring jobs')).toBeTruthy();
    expect(screen.getByText('No checklists of your own')).toBeTruthy();
    expect(screen.getByTestId('templates').getAttribute('data-state')).toBe('global-only');
  });

  it('with-custom: the household section lists its own checklists', async () => {
    await renderAt('/maintenance/templates', [SPRING, MINE]);
    const list = await screen.findByRole('list', { name: 'Household checklists' });
    expect(within(list).getByText('Mine')).toBeTruthy();
    expect(screen.queryByText('No checklists of your own')).toBeNull();
    expect(screen.getByTestId('templates').getAttribute('data-state')).toBe('with-custom');
  });

  it('AC2 opening a template previews its items', async () => {
    await renderAt('/maintenance/templates', [SPRING]);
    fireEvent.click(await screen.findByText('Spring jobs'));
    const items = await screen.findByRole('list', { name: 'Checklist items' });
    expect(within(items).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Clean gutters', 'Check roof']);
  });

  it('AC3 Apply to house sends the household, stores the tasks, kicks sync and shows a toast', async () => {
    await seed({ houses: [houseRow('ho1', 'Main house')] });
    const { api, sync } = await renderAt('/maintenance/templates', [SPRING]);
    api.applyTemplateResult = { ok: true, value: [createdTask('t1', 'Clean gutters'), createdTask('t2', 'Check roof')] };
    fireEvent.click(await screen.findByText('Spring jobs'));
    fireEvent.click(await screen.findByRole('button', { name: 'Apply to house' }));
    expect((await screen.findByRole('status')).textContent).toBe('Added 2 tasks');
    expect(api.applyTemplateCalls).toEqual([{ templateId: 'g1', body: { household_id: 'h1', house_id: 'ho1' } }]);
    await waitFor(() => expect(sync.kicks).toBe(1));
    const db = await openHouseholdDb('h1');
    expect((await db.maint_task.toArray()).map((t) => t.id).sort()).toEqual(['t1', 't2']);
    await db.close();
    expect(screen.queryByRole('list', { name: 'Checklist items' })).toBeNull();
  });

  it('applying: the button is disabled and says so while the request runs', async () => {
    const { api } = await renderAt('/maintenance/templates', [SPRING]);
    fireEvent.click(await screen.findByText('Spring jobs'));
    const button = await screen.findByRole('button', { name: 'Apply to house' });
    api.pending = true;
    fireEvent.click(button);
    await waitFor(() => expect((screen.getByRole('button', { name: 'Applying…' }) as HTMLButtonElement).disabled).toBe(true));
    expect(screen.getByTestId('templates').getAttribute('data-state')).toBe('applying');
  });

  it('a refused apply shows an alert and creates no task', async () => {
    const { api } = await renderAt('/maintenance/templates', [SPRING]);
    api.applyTemplateResult = { ok: false, error: { code: 'module_disabled' } };
    fireEvent.click(await screen.findByText('Spring jobs'));
    fireEvent.click(await screen.findByRole('button', { name: 'Apply to house' }));
    expect((await screen.findByRole('alert')).textContent).toBe('Maintenance is turned off for this household.');
    const db = await openHouseholdDb('h1');
    expect(await db.maint_task.count()).toBe(0);
    await db.close();
  });

  it('with several houses the person picks one, and it goes with the request', async () => {
    await seed({ houses: [houseRow('ho1', 'Main house'), houseRow('ho2', 'Cabin')] });
    const { api } = await renderAt('/maintenance/templates', [SPRING]);
    api.applyTemplateResult = { ok: true, value: [] };
    fireEvent.click(await screen.findByText('Spring jobs'));
    fireEvent.change(await screen.findByLabelText('House'), { target: { value: 'ho2' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply to house' }));
    await waitFor(() => expect(api.applyTemplateCalls[0]?.body).toEqual({ household_id: 'h1', house_id: 'ho2' }));
  });

  it('AC4 offline: seasonal checklists are unavailable, a cached household one previews, and Apply is disabled', async () => {
    setOnline(false);
    await seed({ cache: [MINE] });
    const { api } = await renderAt('/maintenance/templates', [SPRING, MINE]);
    expect(await screen.findByText('Mine')).toBeTruthy();
    expect(screen.queryByText('Spring jobs')).toBeNull();
    expect(api.fetchTemplatesCalls).toHaveLength(0);
    fireEvent.click(screen.getByText('Mine'));
    expect(await screen.findByText('Bleed radiators')).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Apply to house' }) as HTMLButtonElement).disabled).toBe(true);
    expect(api.applyTemplateCalls).toHaveLength(0);
  });

  it('adding a household checklist saves its items online and lists it', async () => {
    const { api } = await renderAt('/maintenance/templates', [SPRING]);
    fireEvent.click(await screen.findByRole('button', { name: 'New checklist' }));
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Winter prep' } });
    fireEvent.change(screen.getByLabelText('Season'), { target: { value: 'winter' } });
    fireEvent.change(screen.getByLabelText('Tasks, one per line'), { target: { value: 'Drain hoses\n\nInsulate pipes' } });
    api.fetchTemplatesResult = { ok: true, value: [SPRING, tpl('m9', 'Winter prep', { household_id: 'h1', season: 'winter' })] };
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const list = await screen.findByRole('list', { name: 'Household checklists' });
    expect(within(list).getByText('Winter prep')).toBeTruthy();
    expect(api.createTemplateCalls).toHaveLength(1);
    expect(api.createTemplateCalls[0]).toMatchObject({ householdId: 'h1', name: 'Winter prep', season: 'winter' });
    expect(api.createTemplateCalls[0]!.items.map((i) => i.title)).toEqual(['Drain hoses', 'Insulate pipes']);
  });

  it('a checklist without a name or tasks is refused inline and nothing is sent', async () => {
    const { api } = await renderAt('/maintenance/templates', [SPRING]);
    fireEvent.click(await screen.findByRole('button', { name: 'New checklist' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Give the checklist a name')).toBeTruthy();
    expect(screen.getByText('Add at least one task')).toBeTruthy();
    expect(api.createTemplateCalls).toHaveLength(0);
  });

  it('module off: the route redirects and nothing is read', async () => {
    const { api } = await renderAt('/maintenance/templates', [SPRING], household({ module_maintenance: false }));
    expect(await screen.findByText('home')).toBeTruthy();
    expect(api.fetchTemplatesCalls).toHaveLength(0);
  });
});
