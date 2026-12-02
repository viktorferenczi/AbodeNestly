import type { Product } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { addNamed, addOffline, addProduct, cachedName, drainLookups, pendingLookups } from '../core/barcode/Barcode.ts';
import { addScanned, todayISO } from './Items.ts';

const where = { householdId: 'h1', locationId: 'f' };
const addTo = (db: Awaited<ReturnType<typeof openHouseholdDb>>) => (row: { name: string; barcode?: string }) => addScanned(db, {}, where, row);
const nutella: Product = { barcode: '3017620422003', name: 'Nutella', brand: 'Ferrero', category: null, image_url: null, default_unit: null };

beforeEach(async () => {
  localStorage.clear();
  Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-09: adding to the pantry', () => {
  it('AC1: a found product becomes a pantry item with its name, barcode, place and today', async () => {
    const db = await openHouseholdDb('h1');
    await addProduct(addTo(db), nutella);
    expect(await db.pantry_item.toArray()).toEqual([
      expect.objectContaining({ name: 'Nutella', barcode: '3017620422003', location_id: 'f', added_at: todayISO(), expires_at: null, category_id: null }),
    ]);
    expect(await db.list_item.count()).toBe(0);
    expect(await db.outbox.count()).toBe(1);
    await db.close();
  });

  it('AC2: a typed name is added with no barcode (foreign key) and remembered', async () => {
    const db = await openHouseholdDb('h1');
    await addNamed(addTo(db), '12345678', '  Oat bar ');
    const [row] = await db.pantry_item.toArray();
    expect(row).toMatchObject({ name: 'Oat bar', barcode: null });
    expect(cachedName('12345678')).toBe('Oat bar');
    await db.close();
  });

  it('AC3: offline uses the code as the name, sets no barcode and queues one pantry lookup', async () => {
    const db = await openHouseholdDb('h1');
    const id = await addOffline(addTo(db), 'pantry_item', 'h1', '4006381333931');
    expect(await db.pantry_item.get(id)).toMatchObject({ name: '4006381333931', barcode: null, location_id: 'f' });
    expect(await db.outbox.count()).toBe(1);
    expect(pendingLookups()).toEqual([{ householdId: 'h1', itemId: id, code: '4006381333931', table: 'pantry_item' }]);
    await db.close();
  });

  it('a pantry place of null is stored as no location', async () => {
    const db = await openHouseholdDb('h1');
    await addProduct((row) => addScanned(db, {}, { ...where, locationId: null }, row), nutella);
    expect((await db.pantry_item.toArray())[0]?.location_id).toBeNull();
    await db.close();
  });
});

describe('PANT-09: drainLookups on pantry items', () => {
  async function setup() {
    const db = await openHouseholdDb('h1');
    const id = await addOffline(addTo(db), 'pantry_item', 'h1', '3017620422003');
    await db.outbox.clear();
    return { db, id, api: new FakeApiClient() };
  }

  it('a found product renames the pantry item and sets its barcode', async () => {
    const { db, id, api } = await setup();
    api.getProductResult = { ok: true, value: nutella };
    await drainLookups(db, {}, api, 'h1');
    expect(await db.pantry_item.get(id)).toMatchObject({ name: 'Nutella', name_key: 'nutella', barcode: '3017620422003' });
    const [out] = await db.outbox.toArray();
    expect(out?.payload).toMatchObject({ table: 'pantry_item', row_id: id, data: { name: 'Nutella', barcode: '3017620422003' } });
    expect(pendingLookups()).toEqual([]);
    await db.close();
  });

  it('a pantry item the person renamed is left alone', async () => {
    const { db, id, api } = await setup();
    await db.pantry_item.update(id, { name: 'Hazelnut spread' });
    api.getProductResult = { ok: true, value: nutella };
    await drainLookups(db, {}, api, 'h1');
    expect((await db.pantry_item.get(id))?.name).toBe('Hazelnut spread');
    expect(await db.outbox.count()).toBe(0);
    expect(pendingLookups()).toEqual([]);
    await db.close();
  });

  it('an entry queued by SHOP-10 (no table) still resolves a list item', async () => {
    const db = await openHouseholdDb('h1');
    const id = await addOffline(async (row) => {
      const i = crypto.randomUUID();
      await db.list_item.put({ id: i, household_id: 'h1', list_id: 'l1', name: row.name, name_key: row.name, checked: false, deleted_at: null, created_at: '2026-01-01T00:00:00Z' } as never);
      return i;
    }, 'list_item', 'h1', '3017620422003');
    expect(pendingLookups()).toEqual([{ householdId: 'h1', itemId: id, code: '3017620422003' }]);
    const api = new FakeApiClient();
    api.getProductResult = { ok: true, value: nutella };
    await drainLookups(db, {}, api, 'h1');
    expect(await db.list_item.get(id)).toMatchObject({ name: 'Nutella', barcode: '3017620422003' });
    await db.close();
  });
});
