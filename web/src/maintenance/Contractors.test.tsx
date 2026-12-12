import type { Contractor, Household, Profile } from '@abodenestly/contract';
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
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { Contractors } from './Contractors.tsx';

const household = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const contractor = (id: string, name: string, over: Partial<Contractor> = {}) =>
  ({ id, household_id: 'h1', name, trade: null, phone: null, email: null, notes: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over }) as Contractor;

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

async function seed(contractors: Contractor[] = []) {
  const db = await openHouseholdDb('h1');
  await db.contractor.bulkPut(contractors);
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
              { path: '/maintenance/contractors', element: <SyncProvider engine={sync}><Contractors /></SyncProvider> },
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

describe('MAINT-09: Contractors (E13)', () => {
  it('empty: the same layout with no rows and a first action', async () => {
    await seed();
    await renderAt('/maintenance/contractors');
    expect(await screen.findByText('No contractors yet')).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Contractors' })).toBeNull();
  });

  it('AC1 adding a contractor shows the name and the trade on its row, and queues one upsert', async () => {
    await seed();
    const { sync } = await renderAt('/maintenance/contractors');
    fireEvent.click(await screen.findByRole('button', { name: 'New contractor' }));
    type('Name', 'Joe Plumber');
    type('Trade', 'Plumbing');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const list = await screen.findByRole('list', { name: 'Contractors' });
    expect(within(list).getByText('Joe Plumber')).toBeTruthy();
    expect(within(list).getByText('Plumbing')).toBeTruthy();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'contractor', op: 'upsert', data: { name: 'Joe Plumber', trade: 'Plumbing' } });
    await waitFor(() => expect(sync.kicks).toBe(1));
  });

  it('AC2 the phone is a dial link and AC3 the email is a mail link', async () => {
    await seed([contractor('c1', 'Joe', { phone: '+36 1 555 0100', email: 'joe@example.com' }), contractor('c2', 'Ann')]);
    await renderAt('/maintenance/contractors');
    expect(((await screen.findByRole('link', { name: '+36 1 555 0100' })) as HTMLAnchorElement).getAttribute('href')).toBe('tel:+3615550100');
    expect((screen.getByRole('link', { name: 'joe@example.com' }) as HTMLAnchorElement).getAttribute('href')).toBe('mailto:joe@example.com');
    expect(screen.getAllByRole('link', { name: /@|\+36/ })).toHaveLength(2);
  });

  it('a phone with no digits and an email that is not one stay plain text, with no link', async () => {
    await seed([contractor('c1', 'Joe', { phone: 'call me', email: 'nope' })]);
    await renderAt('/maintenance/contractors');
    expect(await screen.findByText('call me')).toBeTruthy();
    expect(screen.getByText('nope')).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'call me' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'nope' })).toBeNull();
  });

  it('opening a row edits it in place and queues a patch of the same row', async () => {
    await seed([contractor('c1', 'Joe')]);
    await renderAt('/maintenance/contractors');
    fireEvent.click(await screen.findByText('Joe'));
    type('Name', 'Joe P.');
    type('Phone', '0612');
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Joe P.')).toBeTruthy();
    expect(await outbox()).toEqual([expect.objectContaining({ table: 'contractor', row_id: 'c1', data: expect.objectContaining({ name: 'Joe P.', phone: '0612' }) })]);
  });

  it('a blank name and a bad email are refused inline and write nothing', async () => {
    await seed();
    await renderAt('/maintenance/contractors');
    fireEvent.click(await screen.findByRole('button', { name: 'New contractor' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Give the contractor a name')).toBeTruthy();
    type('Name', 'Joe');
    type('Email', 'nope');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Use an email like name@example.com')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('AC4 offline: the added row shows and is queued', async () => {
    setOnline(false);
    await seed();
    await renderAt('/maintenance/contractors');
    fireEvent.click(await screen.findByRole('button', { name: 'New contractor' }));
    type('Name', 'Joe Plumber');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Joe Plumber')).toBeTruthy();
    expect(await outbox()).toHaveLength(1);
  });

  it('maintenance off: the screen is not reachable', async () => {
    await seed();
    await renderAt('/maintenance/contractors', household({ module_maintenance: false }));
    await screen.findByText('home');
    expect(screen.queryByTestId('contractors')).toBeNull();
  });
});
