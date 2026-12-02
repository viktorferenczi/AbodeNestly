import type { Household, Location, PantryItem, Product, Profile } from '@abodenestly/contract';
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
import * as scannerModule from '../core/barcode/ScannerDevice.ts';
import type { ScannerDevice, ScanSession } from '../core/barcode/ScannerDevice.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { PantryOverview } from './PantryOverview.tsx';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const nutella: Product = { barcode: '3017620422003', name: 'Nutella', brand: 'Ferrero', category: null, image_url: null, default_unit: null };

async function seed() {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut([loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer'), loc('p', 'Pantry', 'pantry')]);
  await db.close();
}

async function renderPantry(api = new FakeApiClient(), path = '/pantry') {
  const household = house();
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
          { path: '/', element: <p>home</p> },
          {
            element: <RequireModule module="pantry" />,
            children: [{ path: '/pantry', element: <SyncProvider engine={sync}><PantryOverview /></SyncProvider> }],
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
  return { sync, api };
}

async function stored() {
  const db = await openHouseholdDb('h1');
  const [items, out] = [await db.pantry_item.toArray(), await db.outbox.toArray()];
  await db.close();
  return { items: items as PantryItem[], out };
}

/** A hand-written fake camera: tests call `emit` to "read" a code. */
class FakeDevice implements ScannerDevice {
  isSupported = true;
  failWith: string | null = null;
  private onCode: ((raw: string) => void) | null = null;
  supported = () => this.isSupported;
  async start(_video: HTMLVideoElement, onCode: (raw: string) => void): Promise<ScanSession> {
    if (this.failWith) throw Object.assign(new Error('denied'), { name: this.failWith });
    this.onCode = onCode;
    return { torch: false, setTorch: async () => undefined, stop: () => undefined };
  }
  get ready() {
    return this.onCode !== null;
  }
  emit(raw: string) {
    this.onCode?.(raw);
  }
}

let device: FakeDevice;

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
  device = new FakeDevice();
  vi.spyOn(scannerModule, 'browserScannerDevice', 'get').mockReturnValue(device);
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
});

async function openScanner(api = new FakeApiClient(), path = '/pantry') {
  await seed();
  const r = await renderPantry(api, path);
  fireEvent.click(await screen.findByRole('button', { name: 'Scan barcode' }));
  await screen.findByRole('dialog', { name: 'Scan barcode' });
  if (!device.failWith) await waitFor(() => expect(device.ready).toBe(true));
  return r;
}

describe('PANT-09: barcode scan for a pantry item', () => {
  it('the D1 "Scan barcode" button opens the scanner, which shows the guide box', async () => {
    await openScanner();
    expect(screen.getByTestId('scanner-video')).toBeTruthy();
    expect(screen.getByTestId('guide-box')).toBeTruthy();
  });

  it('AC1: found, Add creates a pantry item with that name in the first place, and the scanner closes', async () => {
    const api = new FakeApiClient();
    api.getProductResult = { ok: true, value: nutella };
    await openScanner(api);
    device.emit('3017620422003');
    expect(await screen.findByRole('heading', { name: 'Nutella' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Add' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Scan barcode' })).toBeNull());
    const { items, out } = await stored();
    expect(items).toEqual([expect.objectContaining({ name: 'Nutella', barcode: '3017620422003', location_id: 'f' })]);
    expect(out).toHaveLength(1);
    expect(within(await screen.findByRole('list', { name: 'Fridge' })).getByRole('button', { name: /^Nutella/ })).toBeTruthy();
  });

  it('the new item goes to the selected place', async () => {
    const api = new FakeApiClient();
    api.getProductResult = { ok: true, value: nutella };
    await openScanner(api, '/pantry?location=z');
    device.emit('3017620422003');
    await screen.findByRole('heading', { name: 'Nutella' });
    fireEvent.click(screen.getByRole('button', { name: 'Add' }));
    await waitFor(async () => expect((await stored()).items[0]?.location_id).toBe('z'));
  });

  it('AC2: a 404 shows the name field, and the typed name is added', async () => {
    const api = new FakeApiClient();
    api.getProductResult = { ok: false, error: { code: 'not_found' } };
    await openScanner(api);
    device.emit('12345678');
    expect(await screen.findByText("We don't know this product")).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Oat bar' } });
    fireEvent.click(screen.getByRole('button', { name: 'Add' }));
    await waitFor(async () => expect((await stored()).items).toEqual([expect.objectContaining({ name: 'Oat bar', barcode: null, location_id: 'f' })]));
  });

  it('AC3: offline adds the barcode as the name and queues the lookup', async () => {
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    const api = new FakeApiClient();
    await openScanner(api);
    device.emit('4006381333931');
    expect(await screen.findByText("Added 4006381333931. We'll look it up when you're back online")).toBeTruthy();
    expect(api.getProductCalls).toEqual([]);
    const { items } = await stored();
    expect(items).toEqual([expect.objectContaining({ name: '4006381333931', barcode: null })]);
    expect(JSON.parse(localStorage.getItem('abodenestly.barcodeLookups') ?? '[]')).toEqual([
      expect.objectContaining({ code: '4006381333931', table: 'pantry_item' }),
    ]);
  });

  it('AC4: camera permission denied still allows a manual code', async () => {
    device.failWith = 'NotAllowedError';
    const api = new FakeApiClient();
    api.getProductResult = { ok: true, value: nutella };
    await openScanner(api);
    expect(await screen.findByRole('heading', { name: 'Camera access is off' })).toBeTruthy();
    fireEvent.change(screen.getByRole('textbox', { name: 'Barcode' }), { target: { value: '3017620422003' } });
    fireEvent.click(screen.getByRole('button', { name: 'Look up' }));
    expect(await screen.findByRole('heading', { name: 'Nutella' })).toBeTruthy();
  });

  it('a queued pantry lookup resolves when the pantry opens', async () => {
    const api = new FakeApiClient();
    api.getProductResult = { ok: true, value: nutella };
    await seed();
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put({ id: 'i1', household_id: 'h1', name: '3017620422003', name_key: '3017620422003', location_id: 'f', category_id: null, quantity: 1, unit: null, added_at: '2026-12-01', expires_at: null, note: null, low_threshold: null, auto_add: true, barcode: null, deleted_at: null } as PantryItem);
    await db.close();
    localStorage.setItem('abodenestly.barcodeLookups', JSON.stringify([{ householdId: 'h1', itemId: 'i1', code: '3017620422003', table: 'pantry_item' }]));
    await renderPantry(api);
    await waitFor(async () => expect((await stored()).items[0]).toMatchObject({ name: 'Nutella', barcode: '3017620422003' }));
  });
});
