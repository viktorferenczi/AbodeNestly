import type { Location, PantryItem } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { createItem, deleteItem, expiryCaption, expiryState, itemRows, toFields, updateItem, validateItem } from './Items.ts';

const loc = (id: string, name: string, kind: Location['kind'], over: Partial<Location> = {}) =>
  ({ id, household_id: 'h1', name, kind, deleted_at: null, ...over }) as Location;
const locations = [loc('p', 'Pantry', 'pantry'), loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer')];
const item = (id: string, name: string, location_id: string | null, over: Partial<PantryItem> = {}) =>
  ({ id, household_id: 'h1', name, location_id, quantity: 1, unit: null, added_at: '2026-11-01', expires_at: null, note: null, deleted_at: null, ...over }) as PantryItem;
const deps = { uuid: (() => { let n = 0; return () => `m${++n}`; })(), now: () => '2026-11-28T10:00:00.000Z' };
const fields = { name: 'Milk', unit: 'l', location_id: 'f', added_at: '2026-11-28', expires_at: '2026-12-03', note: null };

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-02: item model', () => {
  it('itemRows groups by location in D1 order, sorts by name, drops deleted items and places, and trails with No location', () => {
    const groups = itemRows(
      [
        item('1', 'yogurt', 'f'),
        item('2', 'Butter', 'f'),
        item('3', 'Peas', 'z'),
        item('4', 'Gone', 'f', { deleted_at: '2026-01-01T00:00:00Z' }),
        item('5', 'Loose', null),
        item('6', 'Orphan', 'dead'),
      ],
      [...locations, loc('dead', 'Old', 'other', { deleted_at: '2026-01-01T00:00:00Z' })],
      null,
    );
    expect(groups.map((g) => [g.name, g.items.map((i) => i.name)])).toEqual([
      ['Fridge', ['Butter', 'yogurt']],
      ['Freezer', ['Peas']],
      ['No location', ['Loose', 'Orphan']],
    ]);
  });

  it('itemRows with a location selected is that group only, even when empty', () => {
    const groups = itemRows([item('1', 'Peas', 'z')], locations, 'f');
    expect(groups).toEqual([{ id: 'f', name: 'Fridge', items: [] }]);
  });

  it('expiryState at the boundaries: today and +7 are soon, +8 is none, -1 is expired', () => {
    const t = '2026-11-28';
    expect(expiryState(null, t)).toBeNull();
    expect(expiryState('2026-11-28', t)).toBe('soon');
    expect(expiryState('2026-12-05', t)).toBe('soon');
    expect(expiryState('2026-12-06', t)).toBeNull();
    expect(expiryState('2026-11-27', t)).toBe('expired');
  });

  it('expiryCaption names the date and the state in words', () => {
    const t = '2026-11-28';
    expect(expiryCaption(null, t, 'en-GB')).toBeNull();
    expect(expiryCaption('2026-12-03', t, 'en-GB')).toBe('Expires 3 Dec · soon');
    expect(expiryCaption('2026-12-20', t, 'en-GB')).toBe('Expires 20 Dec');
    expect(expiryCaption('2026-11-27', t, 'en-GB')).toBe('Expired 27 Nov');
  });

  it('validateItem rejects an empty or blank name', () => {
    expect(validateItem('')).toBe('empty');
    expect(validateItem('  ')).toBe('empty');
    expect(validateItem('Milk')).toBeNull();
    expect(toFields({ name: ' ', unit: '', locationId: '', addedAt: '', expiresAt: '', note: '' }, '2026-11-28')).toBeNull();
  });
});

describe('PANT-02: item writes', () => {
  it('AC5 create queues one upsert with no quantity key and the local row shows quantity 1', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields });
    const out = (await db.outbox.toArray()).map((r) => r.payload as { table: string; op: string; data: Record<string, unknown> });
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'pantry_item', op: 'upsert', data: { name: 'Milk', unit: 'l', location_id: 'f', expires_at: '2026-12-03' } });
    expect('quantity' in out[0]!.data).toBe(false);
    expect((await db.pantry_item.get(id))?.quantity).toBe(1);
    await db.close();
  });

  it('AC4 offline, an edit patches only the changed columns, writes the local row and makes no network call', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields });
    const before = (await db.pantry_item.get(id))!;
    expect(await updateItem(db, deps, before, { ...fields, expires_at: '2026-12-10' })).toBe(true);
    const out = (await db.outbox.toArray()).map((r) => r.payload as { row_id: string; data: Record<string, unknown> });
    expect(out).toHaveLength(2);
    expect(out[1]).toMatchObject({ row_id: id, data: { expires_at: '2026-12-10' } });
    expect(Object.keys(out[1]!.data)).toEqual(['expires_at']);
    expect((await db.pantry_item.get(id))?.expires_at).toBe('2026-12-10');
    expect(fetchSpy).not.toHaveBeenCalled();
    fetchSpy.mockRestore();
    await db.close();
  });

  it('an unchanged save writes nothing', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields });
    const before = (await db.pantry_item.get(id))!;
    expect(await updateItem(db, deps, before, fields)).toBe(false);
    expect(await db.outbox.count()).toBe(1);
    await db.close();
  });

  it('renaming also refreshes the local name_key, which is never queued', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields });
    await updateItem(db, deps, (await db.pantry_item.get(id))!, { ...fields, name: 'Oat Milk' });
    const last = (await db.outbox.toArray()).at(-1)!.payload as { data: Record<string, unknown> };
    expect(last.data).toEqual({ name: 'Oat Milk' });
    expect((await db.pantry_item.get(id))?.name_key).toBe('oat milk');
    await db.close();
  });

  it('deleteItem soft-deletes locally and queues one delete', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields });
    await deleteItem(db, deps, id);
    expect((await db.pantry_item.get(id))?.deleted_at).not.toBeNull();
    expect((await db.outbox.toArray()).at(-1)?.payload).toMatchObject({ table: 'pantry_item', op: 'delete', row_id: id });
    await db.close();
  });
});
