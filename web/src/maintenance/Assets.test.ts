import type { Asset } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { assetFormOf, emptyAssetForm, groupByRoom, liveAssets, saveAsset, validateAsset, warrantyCaption, warrantyState } from './Assets.ts';

const row = (id: string, over: Partial<Asset> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, name: id, kind: null, brand: null, model: null, serial: null, room: null,
    purchase_date: null, purchase_price: null, warranty_until: null, qr_code: null, notes: null, deleted_at: null,
    created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as Asset;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-02: asset rules', () => {
  it('needs a name; dates and the price only have to be well formed when given', () => {
    expect(validateAsset(emptyAssetForm)).toEqual({ name: 'empty' });
    expect(validateAsset({ ...emptyAssetForm, name: 'Boiler', purchaseDate: '2026-02-30', warrantyUntil: 'soon', purchasePrice: 'abc' })).toEqual({
      purchaseDate: 'date',
      warrantyUntil: 'date',
      purchasePrice: 'price',
    });
    expect(validateAsset({ ...emptyAssetForm, name: 'Boiler', purchaseDate: '2026-02-01', warrantyUntil: '2028-02-01', purchasePrice: '1299,90' })).toEqual({});
  });

  it('AC3 the warranty is "expiring" from 30 days ahead, "expired" after the day, and the caption says the date', () => {
    const today = '2026-12-11';
    expect(warrantyState('2027-01-10', today)).toBe('expiring');
    expect(warrantyState('2027-01-11', today)).toBeNull();
    expect(warrantyState('2026-12-11', today)).toBe('expiring');
    expect(warrantyState('2026-12-10', today)).toBe('expired');
    expect(warrantyState(null, today)).toBeNull();
    expect(warrantyCaption('2027-01-05', today, 'en-GB')).toBe('Warranty ends 5 Jan 2027 · soon');
    expect(warrantyCaption('2026-12-01', today, 'en-GB')).toBe('Warranty ended 1 Dec 2026');
    expect(warrantyCaption('2028-03-01', today, 'en-GB')).toBe('Warranty until 1 Mar 2028');
    expect(warrantyCaption(null, today)).toBeNull();
  });

  it('lists live assets by name and groups them by room, with no-room last', () => {
    const live = liveAssets([row('Washer', { room: 'Kitchen' }), row('Boiler', { room: 'cellar' }), row('Gone', { deleted_at: 'x' }), row('Lamp'), row('Oven', { room: 'kitchen' })]);
    expect(live.map((a) => a.name)).toEqual(['Boiler', 'Lamp', 'Oven', 'Washer']);
    expect(groupByRoom(live).map((g) => [g.room, g.assets.map((a) => a.name)])).toEqual([
      ['cellar', ['Boiler']],
      ['kitchen', ['Oven', 'Washer']],
      [null, ['Lamp']],
    ]);
  });

  it('formOf shows empty strings for missing values', () => {
    expect(assetFormOf(row('a'))).toEqual({ ...emptyAssetForm, name: 'a' });
  });

  it('AC5 offline: a new asset is queued without server-owned columns, and an edit queues only the changed serial form fields', async () => {
    const db = await openHouseholdDb('h1');
    const ids = ['a1', 'm1', 'm2'];
    const deps = { uuid: () => ids.shift()!, now: () => '2026-12-11T10:00:00.000Z' };
    const id = await saveAsset(db, deps, { householdId: 'h1', form: { ...emptyAssetForm, name: 'Boiler', serial: 'S1', purchasePrice: '1299.9' } });
    expect(id).toBe('a1');
    await saveAsset(db, deps, { householdId: 'h1', id, form: { ...emptyAssetForm, name: 'Boiler', serial: 'S2', purchasePrice: '1299.9' } });
    const queue = (await db.outbox.toArray()).map((r) => r.payload as { table: string; op: string; row_id: string; data: Record<string, unknown> });
    expect(queue.map((q) => `${q.table}:${q.op}:${q.row_id}`)).toEqual(['asset:upsert:a1', 'asset:upsert:a1']);
    expect(queue[0]!.data).toMatchObject({ name: 'Boiler', serial: 'S1', purchase_price: 1299.9 });
    expect(Object.keys(queue[0]!.data)).not.toContain('qr_code');
    expect(queue[1]!.data.serial).toBe('S2');
    expect((await db.asset.get('a1'))?.serial).toBe('S2');
    await db.close();
  });
});
