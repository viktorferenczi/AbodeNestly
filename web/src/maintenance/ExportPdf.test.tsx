import type { Household, MaintLog, Profile } from '@abodenestly/contract';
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
import { LogList } from './LogList.tsx';

// The platform hand-off is replaced; the rest of the module is real.
const saved = vi.fn<(file: Blob, name: string) => Promise<void>>(() => Promise.resolve());
vi.mock('./ExportPdf.ts', async (orig) => ({
  ...(await orig<typeof import('./ExportPdf.ts')>()),
  savePdf: (file: Blob, name: string) => saved(file, name),
}));

const household = () => ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true }) as Household;
const log = (id: string, done_at: string, cost: number | null, over: Partial<MaintLog> = {}) =>
  ({ id, household_id: 'h1', task_id: 't1', asset_id: null, done_at, done_by: null, contractor_id: null, cost, notes: null, deleted_at: null, created_at: 'x', updated_at: 'x', sync_seq: 1, ...over }) as MaintLog;

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

async function seed(logs: MaintLog[] = []) {
  const db = await openHouseholdDb('h1');
  await db.maint_log.bulkPut(logs);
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
          { element: <RequireModule module="maintenance" />, children: [{ path: '/maintenance/log', element: <SyncProvider engine={sync}><LogList /></SyncProvider> }] },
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
  saved.mockClear();
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(async () => {
  cleanup();
  await new Promise((resolve) => setTimeout(resolve, 50));
});

const pdf = () => new Blob(['%PDF-1.4 x'], { type: 'application/pdf' });
const exportButton = () => screen.findByRole('button', { name: /Export PDF|Exporting/ });

describe('MAINT-13: Export PDF on the log', () => {
  it('AC1 the file is handed to the platform', async () => {
    await seed([log('1', '2026-11-02', 20)]);
    const { api } = await renderAt('/maintenance/log');
    api.exportPdfResult = { ok: true, value: pdf() };
    fireEvent.click(await exportButton());
    await waitFor(() => expect(saved).toHaveBeenCalledTimes(1));
    expect(saved.mock.calls[0]?.[1]).toBe('maintenance-log.pdf');
    expect(api.exportPdfCalls).toEqual([{ householdId: 'h1', range: {} }]);
    await waitFor(() => expect(screen.getByTestId('export-pdf').dataset.state).toBe('saved'));
  });

  it('the year filter limits the export to that year', async () => {
    await seed([log('1', '2025-05-01', 20), log('2', '2026-11-02', 20)]);
    const { api } = await renderAt('/maintenance/log');
    api.exportPdfResult = { ok: true, value: pdf() };
    await exportButton();
    fireEvent.change(screen.getByLabelText('Year'), { target: { value: '2025' } });
    fireEvent.click(await exportButton());
    await waitFor(() => expect(saved).toHaveBeenCalledTimes(1));
    expect(api.exportPdfCalls[0]?.range).toEqual({ from: '2025-01-01', to: '2025-12-31' });
    expect(saved.mock.calls[0]?.[1]).toBe('maintenance-2025.pdf');
  });

  it('AC2 shows the exporting state while the request is in flight', async () => {
    await seed([log('1', '2026-11-02', 20)]);
    const { api } = await renderAt('/maintenance/log');
    let release: (v: never) => void = () => {};
    api.exportMaintenancePdf = () => new Promise((resolve) => { release = resolve as never; });
    fireEvent.click(await exportButton());
    const busy = await screen.findByRole('button', { name: 'Exporting…' });
    expect((busy as HTMLButtonElement).disabled).toBe(true);
    release({ ok: true, value: pdf() } as never);
    await waitFor(() => expect(screen.getByTestId('export-pdf').dataset.state).toBe('saved'));
  });

  it('AC3 offline the action is disabled and says to connect', async () => {
    setOnline(false);
    await seed([log('1', '2026-11-02', 20)]);
    const { api } = await renderAt('/maintenance/log');
    const button = (await exportButton()) as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    expect(screen.getByText('Connect to the internet to export.')).toBeTruthy();
    fireEvent.click(button);
    expect(api.exportPdfCalls).toEqual([]);
  });

  it('AC4 a failed export leaves the list as it was and can be retried', async () => {
    await seed([log('1', '2026-11-02', 20)]);
    const { api } = await renderAt('/maintenance/log');
    fireEvent.click(await exportButton());
    expect(await screen.findByRole('alert')).toBeTruthy();
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    expect(saved).not.toHaveBeenCalled();
    api.exportPdfResult = { ok: true, value: pdf() };
    fireEvent.click(await exportButton());
    await waitFor(() => expect(saved).toHaveBeenCalledTimes(1));
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('with no entries there is nothing to export', async () => {
    await seed();
    await renderAt('/maintenance/log');
    expect(await screen.findByText('No entries yet')).toBeTruthy();
    expect(screen.queryByTestId('export-pdf')).toBeNull();
  });
});
