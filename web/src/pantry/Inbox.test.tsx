import type { Household, Notification, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createMemoryRouter, RouterProvider, useLocation } from 'react-router';
import { Shell } from '../app/Shell.tsx';
import { ApiProvider } from '../core/api/ApiProvider.tsx';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { AuthProvider } from '../core/auth/AuthProvider.tsx';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { writeLastHousehold } from '../core/auth/lastHousehold.ts';
import { PushRegistration } from '../core/PushRegistration.tsx';
import type { PushDeps } from '../core/Push.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { Inbox } from './Inbox.tsx';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;

// One fixed instant for every row: two `Date.now()` reads a millisecond apart would reorder the rows.
const CREATED = new Date(Date.now() - 3_600_000).toISOString();

const notice = (id: string, over: Partial<Notification> = {}): Notification => ({
  id,
  household_id: 'h1',
  user_id: 'u1',
  type: 'eat_soon',
  title: `Eat soon ${id}`,
  body: 'Milk expires 12 Dec',
  data: { pantry_item_id: 'p1' },
  created_at: CREATED,
  sent_at: null,
  read_at: null,
  updated_at: '2026-12-09T07:00:00.000Z',
  sync_seq: 1,
  ...over,
});

async function seed(rows: Notification[]) {
  const db = await openHouseholdDb('h1');
  await db.notification.bulkPut(rows);
  await db.close();
}

function Where() {
  const loc = useLocation();
  return <div data-testid="where">{loc.pathname + loc.search}</div>;
}

async function renderInbox(opts: { household?: Household; push?: PushDeps } = {}) {
  const household = opts.household ?? house();
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household, role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const sync = new FakeSync();
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          { path: '/inbox', element: <SyncProvider engine={sync}><Inbox push={opts.push} /></SyncProvider> },
          { path: '/pantry', element: <Where /> },
          { path: '/maintenance/tasks/:id', element: <Where /> },
          { path: '/maintenance/assets/:id', element: <Where /> },
        ],
      },
    ],
    { initialEntries: ['/inbox'] },
  );
  render(
    <AuthProvider client={auth}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
  return { sync, api };
}

beforeEach(async () => {
  localStorage.clear();
  const { default: Dexie } = await import('dexie');
  await Dexie.delete('abodenestly-h1');
});
afterEach(cleanup);

describe('PANT-16: inbox screen (DESIGN B10)', () => {
  it('AC4 empty state', async () => {
    await seed([]);
    await renderInbox();
    expect(await screen.findByTestId('inbox.empty')).toBeTruthy();
    expect(screen.getByText('No notifications')).toBeTruthy();
    expect((screen.getByTestId('inbox.markAll') as HTMLButtonElement).disabled).toBe(true);
  });

  it('AC3 populated: unread rows are bold, Mark all read clears them, queues the writes and kicks sync', async () => {
    await seed([notice('a'), notice('b', { read_at: '2026-12-09T07:30:00.000Z' })]);
    const { sync } = await renderInbox();
    const rows = await screen.findAllByTestId('inbox.row');
    expect(rows.map((r) => r.getAttribute('data-unread'))).toEqual(['true', 'false']);
    expect(screen.getByTestId('inbox.badge').textContent).toBe('1');
    fireEvent.click(screen.getByTestId('inbox.markAll'));
    await waitFor(() => expect(screen.getAllByTestId('inbox.row').every((r) => r.getAttribute('data-unread') === 'false')).toBe(true));
    await waitFor(() => expect(sync.kicks).toBe(1));
    expect(screen.queryByTestId('inbox.badge')).toBeNull();
    const db = await openHouseholdDb('h1');
    expect(await db.outbox.count()).toBe(1);
    await db.close();
  });

  it('AC2 tapping an eat-soon row opens its pantry item and marks it read', async () => {
    await seed([notice('a')]);
    await renderInbox();
    fireEvent.click(await screen.findByTestId('inbox.row'));
    expect((await screen.findByTestId('where')).textContent).toBe('/pantry?item=p1');
    const db = await openHouseholdDb('h1');
    expect((await db.notification.get('a'))?.read_at).not.toBeNull();
    await db.close();
  });

  it('with pantry off a tap only marks the row read and stays on the inbox', async () => {
    await seed([notice('a')]);
    await renderInbox({ household: house({ module_pantry: false }) });
    fireEvent.click(await screen.findByTestId('inbox.row'));
    await waitFor(() => expect(screen.getByTestId('inbox.row').getAttribute('data-unread')).toBe('false'));
    expect(screen.queryByTestId('where')).toBeNull();
  });

  const taskNotice = (id: string) => notice(id, { type: 'task_due', title: 'Maintenance due', body: 'Service boiler', data: { task_id: 't1' } });

  it('MAINT-08 AC1: tapping a task-due row opens that task and marks it read', async () => {
    await seed([taskNotice('a')]);
    await renderInbox();
    fireEvent.click(await screen.findByTestId('inbox.row'));
    expect((await screen.findByTestId('where')).textContent).toBe('/maintenance/tasks/t1');
    const db = await openHouseholdDb('h1');
    expect((await db.notification.get('a'))?.read_at).not.toBeNull();
    await db.close();
  });

  it('MAINT-11 AC1: tapping a warranty row opens that asset and marks it read', async () => {
    await seed([notice('a', { type: 'warranty', title: 'Warranty ending', body: 'Boiler', data: { asset_id: 'a1' } })]);
    await renderInbox();
    fireEvent.click(await screen.findByTestId('inbox.row'));
    expect((await screen.findByTestId('where')).textContent).toBe('/maintenance/assets/a1');
  });

  it('MAINT-08: with maintenance off a tap only marks the row read', async () => {
    await seed([taskNotice('a')]);
    await renderInbox({ household: house({ module_maintenance: false }) });
    fireEvent.click(await screen.findByTestId('inbox.row'));
    await waitFor(() => expect(screen.getByTestId('inbox.row').getAttribute('data-unread')).toBe('false'));
    expect(screen.queryByTestId('where')).toBeNull();
  });

  it('MAINT-08 AC4: a cached task-due notice shows with no network', async () => {
    await seed([taskNotice('a')]);
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    try {
      await renderInbox();
      expect(await screen.findByText('Maintenance due')).toBeTruthy();
      expect(screen.getByText('Service boiler')).toBeTruthy();
    } finally {
      delete (navigator as unknown as Record<string, unknown>).onLine;
    }
  });

  it('AC5 cached notices show with no network', async () => {
    await seed([notice('a')]);
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    try {
      await renderInbox();
      expect(await screen.findByText('Eat soon a')).toBeTruthy();
    } finally {
      delete (navigator as unknown as Record<string, unknown>).onLine;
    }
  });

  it('offers to turn notifications on while permission is still undecided', async () => {
    await seed([]);
    let permission: 'default' | 'granted' = 'default';
    const push: PushDeps = {
      api: new FakeApiClient(),
      vapidKey: 'k',
      permission: () => permission,
      requestPermission: async () => (permission = 'granted'),
      subscribe: async () => '{"endpoint":"e"}',
    };
    await renderInbox({ push });
    fireEvent.click(await screen.findByTestId('inbox.enable'));
    await waitFor(() => expect(screen.queryByTestId('inbox.enable')).toBeNull());
    expect(permission).toBe('granted');
  });
});

describe('PANT-16: device registration', () => {
  it('AC1 with permission granted, starting the app registers the browser token', async () => {
    const api = new FakeApiClient();
    const push: PushDeps = {
      api,
      vapidKey: 'k',
      permission: () => 'granted',
      requestPermission: async () => 'granted',
      subscribe: async () => '{"endpoint":"https://push.example/1"}',
    };
    render(
      <ApiProvider client={api}>
        <PushRegistration deps={push} />
      </ApiProvider>,
    );
    await waitFor(() => expect(api.registerDeviceCalls).toEqual([{ platform: 'web', token: '{"endpoint":"https://push.example/1"}' }]));
  });

  it('without permission nothing is registered', async () => {
    const api = new FakeApiClient();
    const push: PushDeps = {
      api,
      vapidKey: 'k',
      permission: () => 'default',
      requestPermission: async () => 'default',
      subscribe: async () => 'x',
    };
    render(
      <ApiProvider client={api}>
        <PushRegistration deps={push} />
      </ApiProvider>,
    );
    await new Promise((r) => setTimeout(r, 20));
    expect(api.registerDeviceCalls).toEqual([]);
  });
});
