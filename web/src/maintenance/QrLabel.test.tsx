import type { Asset, Household, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryRouter, MemoryRouter, RouterProvider } from 'react-router';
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
import { AssetDetail } from './AssetDetail.tsx';
import { Assets } from './Assets.tsx';
import { QrLabelSheet } from './QrLabelSheet.tsx';
import type { ScannerDevice } from '../core/barcode/ScannerDevice.ts';

// The scan sheet reads its camera from this module; tests choose what it sees.
let device: ScannerDevice;
vi.mock('../core/barcode/ScannerDevice.ts', async (orig) => ({
  ...(await orig<typeof import('../core/barcode/ScannerDevice.ts')>()),
  qrScannerDevice: { supported: () => device.supported(), start: (v: HTMLVideoElement, f: (raw: string) => void) => device.start(v, f) },
}));

const household = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const asset = (id: string, name: string, over: Partial<Asset> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, name, kind: null, brand: null, model: null, serial: null, room: null, purchase_date: null,
    purchase_price: null, warranty_until: null, qr_code: null, notes: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as Asset;
function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

type Seed = { assets?: Asset[] };
async function seed({ assets = [] }: Seed = {}) {
  const db = await openHouseholdDb('h1');
  await db.asset.bulkPut(assets);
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

const ID = '3f2b8c1e-5a47-4d0e-9b6a-1c2d3e4f5a6b';

const fakeDevice = (read: string[] | 'denied'): ScannerDevice => ({
  supported: () => true,
  start: (_video, onCode) => {
    if (read === 'denied') return Promise.reject(Object.assign(new Error('no'), { name: 'NotAllowedError' }));
    setTimeout(() => read.forEach(onCode), 0);
    return Promise.resolve({ torch: false, setTorch: () => Promise.resolve(), stop: () => undefined });
  },
});

describe('MAINT-14: QR label sheet', () => {
  it('AC1 the sheet shows the code and the asset name', async () => {
    await seed({ assets: [asset(ID, 'Boiler')] });
    await renderAt(`/maintenance/assets/${ID}`);
    fireEvent.click(await screen.findByRole('button', { name: 'QR label' }));
    const label = await screen.findByTestId('qr-label');
    expect(label.textContent).toContain('Boiler');
    expect(screen.getByRole('img', { name: 'QR code for Boiler' })).toBeTruthy();
    expect(screen.getByTestId('qr-code').querySelector('path')?.getAttribute('d')?.length).toBeGreaterThan(100);
  });

  it('AC2 Print hands the label to the platform print sheet', () => {
    const print = vi.fn();
    render(<MemoryRouter><QrLabelSheet asset={asset(ID, 'Boiler')} onClose={() => undefined} print={print} /></MemoryRouter>);
    fireEvent.click(screen.getByRole('button', { name: 'Print' }));
    expect(print).toHaveBeenCalledTimes(1);
    expect(document.querySelector('[data-print-label]')?.textContent).toContain('Boiler');
  });

  it('AC3 Save image stores the label under the asset name', async () => {
    const save = vi.fn(() => Promise.resolve());
    render(<MemoryRouter><QrLabelSheet asset={asset(ID, 'Boiler')} onClose={() => undefined} save={save} /></MemoryRouter>);
    fireEvent.click(screen.getByRole('button', { name: 'Save image' }));
    expect((await screen.findByTestId('qr-status')).textContent).toBe('Image saved.');
    expect(save).toHaveBeenCalledWith(expect.stringContaining('<svg'), 'Boiler-qr.png');
  });

  it('Save image says so when it fails', async () => {
    const save = vi.fn(() => Promise.reject(new Error('x')));
    render(<MemoryRouter><QrLabelSheet asset={asset(ID, 'Boiler')} onClose={() => undefined} save={save} /></MemoryRouter>);
    fireEvent.click(screen.getByRole('button', { name: 'Save image' }));
    expect((await screen.findByTestId('qr-status')).textContent).toMatch(/Could not save/);
  });

  it('AC5 offline the code still renders for an asset already on the device', async () => {
    setOnline(false);
    await seed({ assets: [asset(ID, 'Boiler')] });
    await renderAt(`/maintenance/assets/${ID}`);
    fireEvent.click(await screen.findByRole('button', { name: 'QR label' }));
    expect(await screen.findByTestId('qr-code')).toBeTruthy();
  });
});

describe('MAINT-14: Scan QR', () => {
  it('AC4 a scanned label opens that asset', async () => {
    device = fakeDevice([ID]);
    await seed({ assets: [asset(ID, 'Boiler')] });
    const { router } = await renderAt('/maintenance/assets');
    fireEvent.click(await screen.findByRole('button', { name: 'Scan QR' }));
    await waitFor(() => expect(router.state.location.pathname).toBe(`/maintenance/assets/${ID}`));
  });

  it('a read that is not one of our labels is ignored while scanning', async () => {
    device = fakeDevice(['12345678', ID]);
    await seed({ assets: [asset(ID, 'Boiler')] });
    const { router } = await renderAt('/maintenance/assets');
    fireEvent.click(await screen.findByRole('button', { name: 'Scan QR' }));
    await waitFor(() => expect(router.state.location.pathname).toBe(`/maintenance/assets/${ID}`));
  });

  it('a pasted code for an unknown asset says so; a known one opens', async () => {
    device = fakeDevice('denied');
    await seed({ assets: [asset(ID, 'Boiler')] });
    const { router } = await renderAt('/maintenance/assets');
    fireEvent.click(await screen.findByRole('button', { name: 'Scan QR' }));
    expect(await screen.findByText(/Camera access is off/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Code'), { target: { value: '9f2b8c1e-5a47-4d0e-9b6a-1c2d3e4f5a6b' } });
    fireEvent.click(screen.getByRole('button', { name: 'Open' }));
    expect(await screen.findByRole('alert')).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Code'), { target: { value: ID } });
    fireEvent.click(screen.getByRole('button', { name: 'Open' }));
    await waitFor(() => expect(router.state.location.pathname).toBe(`/maintenance/assets/${ID}`));
  });
});
