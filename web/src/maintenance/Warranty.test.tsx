import type { Asset, Attachment, Household, House as HouseRow, Profile } from '@abodenestly/contract';
import { cleanup, render, screen } from '@testing-library/react';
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

describe('MAINT-11: warranty states on the asset', () => {
  it('AC2 a warranty ending within 30 days shows the expiring state on the asset', async () => {
    await seed({ assets: [asset('a1', 'Boiler', { warranty_until: inDays(10) })] });
    await renderAt('/maintenance/assets/a1');
    const line = await screen.findByText(/Warranty ends .* · soon/);
    expect(line.className).toMatch(/warn/);
  });

  it('AC3 a past warranty shows the expired state on the asset', async () => {
    await seed({ assets: [asset('a1', 'Boiler', { warranty_until: inDays(-3) })] });
    await renderAt('/maintenance/assets/a1');
    const line = await screen.findByText(/Warranty ended /);
    expect(line.className).toMatch(/danger/);
  });

  it('a warranty far off has no state, and works offline', async () => {
    setOnline(false);
    await seed({ assets: [asset('a1', 'Boiler', { warranty_until: inDays(400) })] });
    await renderAt('/maintenance/assets/a1');
    const line = await screen.findByText(/Warranty until /);
    expect(line.className).not.toMatch(/warn|danger/);
  });
});
