import type { Asset, Attachment, Household, House as HouseRow, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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
import { todayISO } from '../lib/dates.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { AssetDetail } from './AssetDetail.tsx';
import { Assets } from './Assets.tsx';

// The control PUTs to a signed URL; tests answer without a network.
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
const asset = (id: string, name: string, over: Partial<Asset> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, name, kind: null, brand: null, model: null, serial: null, room: null, purchase_date: null,
    purchase_price: null, warranty_until: null, qr_code: null, notes: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as Asset;
const inDays = (n: number) => {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return todayISO(d);
};

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

type Seed = { assets?: Asset[]; attachments?: Attachment[]; houses?: HouseRow[]; tasks?: { id: string; title: string; asset_id: string }[] };
async function seed({ assets = [], attachments = [], houses = [], tasks = [] }: Seed = {}) {
  const db = await openHouseholdDb('h1');
  await db.asset.bulkPut(assets);
  await db.attachment.bulkPut(attachments);
  await db.house.bulkPut(houses);
  await db.maint_task.bulkPut(tasks.map((t) => ({ ...t, household_id: 'h1', deleted_at: null })));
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
              { path: '/maintenance/assets', element: <SyncProvider engine={sync}><Assets /></SyncProvider> },
              { path: '/maintenance/assets/:id', element: <SyncProvider engine={sync}><AssetDetail /></SyncProvider> },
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
  puts = [];
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(async () => {
  cleanup();
  // Let in-flight Dexie reads of the unmounted screen finish before the next test deletes the database.
  await new Promise((resolve) => setTimeout(resolve, 50));
});

describe('MAINT-02: Assets list (E8)', () => {
  it('AC1 with no assets the empty state offers the first one', async () => {
    await seed();
    await renderAt('/maintenance/assets');
    expect(await screen.findByText('No assets yet')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Add an asset' })).toBeTruthy();
  });

  it('populated: assets are grouped by room', async () => {
    await seed({ assets: [asset('a1', 'Boiler', { room: 'Cellar', kind: 'boiler' }), asset('a2', 'Washer', { room: 'Kitchen' }), asset('a3', 'Lamp')] });
    await renderAt('/maintenance/assets');
    expect(await screen.findByText('Boiler')).toBeTruthy();
    expect(within(screen.getByRole('region', { name: 'Cellar' })).getByText('Boiler')).toBeTruthy();
    expect(within(screen.getByRole('region', { name: 'No room' })).getByText('Lamp')).toBeTruthy();
  });

  it('AC3 a warranty ending within 30 days says when, in the warn tone; an ended one in the danger tone', async () => {
    const soon = inDays(10);
    await seed({ assets: [asset('a1', 'Boiler', { warranty_until: soon }), asset('a2', 'Washer', { warranty_until: inDays(-5) }), asset('a3', 'Oven', { warranty_until: inDays(400) })] });
    await renderAt('/maintenance/assets');
    const warn = await screen.findByText(/Warranty ends .* · soon/);
    expect(warn.className).toMatch(/warn/);
    expect(screen.getByText(/Warranty ended /).className).toMatch(/danger/);
    expect(screen.getByText(/Warranty until /).className).not.toMatch(/warn|danger/);
  });

  it('adding an asset queues one upsert and opens its detail', async () => {
    await seed();
    const { sync } = await renderAt('/maintenance/assets');
    fireEvent.click(await screen.findByRole('button', { name: 'New asset' }));
    type('Name', 'Boiler');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByTestId('asset-detail')).toBeTruthy();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'asset', op: 'upsert' });
    await waitFor(() => expect(sync.kicks).toBe(1));
  });

  it('a blank name shows an inline error and writes nothing', async () => {
    await seed();
    await renderAt('/maintenance/assets');
    fireEvent.click(await screen.findByRole('button', { name: 'New asset' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Give the asset a name')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('maintenance off: the screen is not reachable', async () => {
    await seed();
    await renderAt('/maintenance/assets', household({ module_maintenance: false }));
    await screen.findByText('home');
    expect(screen.queryByTestId('assets')).toBeNull();
  });
});

describe('MAINT-02: Asset detail (E9) and edit (E11)', () => {
  const full = () =>
    asset('a1', 'Boiler', {
      kind: 'boiler', brand: 'Vaillant', model: 'ecoTEC', serial: 'SN-123', room: 'Cellar', purchase_date: '2024-03-05',
      purchase_price: 1299.9, warranty_until: '2029-03-05', notes: 'Service yearly',
    });

  it('AC2 every saved field is shown when the asset is reopened', async () => {
    await seed({ assets: [full()] });
    await renderAt('/maintenance/assets/a1');
    expect(await screen.findByRole('heading', { name: 'Boiler' })).toBeTruthy();
    for (const text of ['boiler', 'Vaillant', 'ecoTEC', 'SN-123', 'Cellar', 'Service yearly']) expect(screen.getByText(text)).toBeTruthy();
    expect(screen.getByText(/1,?299[.,]90/)).toBeTruthy();
    expect(screen.getByText(/Warranty until .*2029/)).toBeTruthy();
    expect(screen.getByText(/Mar.*2024|2024.*Mar/)).toBeTruthy();
  });

  it('AC2 saving every field in the edit sheet queues them', async () => {
    await seed({ assets: [asset('a1', 'Boiler')], houses: [{ id: 'k1', household_id: 'h1', name: 'Main house', address: null, build_year: null, notes: null, deleted_at: null } as HouseRow] });
    await renderAt('/maintenance/assets/a1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    type('Kind', 'boiler');
    type('Brand', 'Vaillant');
    type('Model', 'ecoTEC');
    type('Serial number', 'SN-1');
    type('Room', 'Cellar');
    type('House', 'k1');
    type('Purchase date', '2024-03-05');
    type('Purchase price', '1299.90');
    type('Warranty until', '2029-03-05');
    type('Notes', 'Yearly');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('SN-1')).toBeTruthy();
    expect((await outbox())[0]!.data).toEqual({
      house_id: 'k1', name: 'Boiler', kind: 'boiler', brand: 'Vaillant', model: 'ecoTEC', serial: 'SN-1', room: 'Cellar',
      purchase_date: '2024-03-05', purchase_price: 1299.9, warranty_until: '2029-03-05', notes: 'Yearly',
    });
  });

  it('warranty-expiring and warranty-expired are marked in text and tone', async () => {
    await seed({ assets: [asset('a1', 'Boiler', { warranty_until: inDays(5) }), asset('a2', 'Washer', { warranty_until: inDays(-5) })] });
    await renderAt('/maintenance/assets/a1');
    expect((await screen.findByText(/Warranty ends .* · soon/)).className).toMatch(/warn/);
    cleanup();
    await renderAt('/maintenance/assets/a2');
    expect((await screen.findByText(/Warranty ended /)).className).toMatch(/danger/);
  });

  it('no-tasks says so; with tasks they are linked', async () => {
    await seed({ assets: [asset('a1', 'Boiler'), asset('a2', 'Washer')], tasks: [{ id: 't1', title: 'Descale', asset_id: 'a2' }] });
    await renderAt('/maintenance/assets/a1');
    expect(await screen.findByText('No tasks for this asset yet.')).toBeTruthy();
    cleanup();
    await renderAt('/maintenance/assets/a2');
    expect(((await screen.findByRole('link', { name: 'Descale' })) as HTMLAnchorElement).getAttribute('href')).toBe('/maintenance/tasks/t1');
  });

  it('AC4 an attached manual is listed on the asset', async () => {
    const manual = { id: 'f1', household_id: 'h1', entity: 'asset', entity_id: 'a1', storage_path: 'households/h1/asset/a1/f1.pdf', mime: 'application/pdf', size_bytes: 10, created_by: 'u1', created_at: '2026-11-30T08:00:00Z', updated_at: '2026-11-30T08:00:00Z', deleted_at: null, sync_seq: 3 } as Attachment;
    await seed({ assets: [asset('a1', 'Boiler')], attachments: [manual] });
    await renderAt('/maintenance/assets/a1');
    expect(await screen.findByText('f1.pdf')).toBeTruthy();
  });

  it('AC4 choosing a manual uploads it through a signed URL', async () => {
    await seed({ assets: [asset('a1', 'Boiler')] });
    const { api } = await renderAt('/maintenance/assets/a1');
    await screen.findByRole('heading', { name: 'Boiler' });
    fireEvent.change(screen.getByTestId('attachments.pdf'), { target: { files: [new File(['x'], 'manual.pdf', { type: 'application/pdf' })] } });
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(api.signAttachmentCalls[0]).toMatchObject({ entity: 'asset', entity_id: 'a1' });
    await waitFor(() => expect(screen.getByTestId('attachments.idle')).toBeTruthy());
  });

  it('AC5 offline an edited serial is queued and a new manual waits for the network', async () => {
    setOnline(false);
    await seed({ assets: [asset('a1', 'Boiler', { serial: 'OLD' })] });
    const { api } = await renderAt('/maintenance/assets/a1');
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    type('Serial number', 'NEW');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('NEW')).toBeTruthy();
    expect(await outbox()).toEqual([expect.objectContaining({ table: 'asset', op: 'upsert', row_id: 'a1', data: expect.objectContaining({ serial: 'NEW' }) })]);
    fireEvent.change(screen.getByTestId('attachments.pdf'), { target: { files: [new File(['x'], 'manual.pdf', { type: 'application/pdf' })] } });
    await waitFor(() => expect(screen.getByTestId('attachments.queued')).toBeTruthy());
    expect(api.signAttachmentCalls).toEqual([]);
  });

  it('an unknown asset says it is gone', async () => {
    await seed();
    await renderAt('/maintenance/assets/zzz');
    expect(await screen.findByText('This asset is not here any more.')).toBeTruthy();
  });
});
