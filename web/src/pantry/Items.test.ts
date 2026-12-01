import type { Location, PantryItem } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { addOne, createItem, deleteItem, finishItem, expiryCaption, expiryState, formFrom, isLow, itemRows, parseThreshold, toFields, updateItem, consumeOne, validateItem } from './Items.ts';

const loc = (id: string, name: string, kind: Location['kind'], over: Partial<Location> = {}) =>
  ({ id, household_id: 'h1', name, kind, deleted_at: null, ...over }) as Location;
const locations = [loc('p', 'Pantry', 'pantry'), loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer')];
const item = (id: string, name: string, location_id: string | null, over: Partial<PantryItem> = {}) =>
  ({ id, household_id: 'h1', name, location_id, quantity: 1, unit: null, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null, ...over }) as PantryItem;
const deps = { uuid: (() => { let n = 0; return () => `m${++n}`; })(), now: () => '2026-11-28T10:00:00.000Z' };
const fields = { name: 'Milk', unit: 'l', location_id: 'f', category_id: null, added_at: '2026-11-28', expires_at: '2026-12-03', note: null, low_threshold: null, auto_add: true };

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
    expect(toFields({ name: ' ', unit: '', locationId: '', categoryId: '', addedAt: '', expiresAt: '', note: '', lowThreshold: '', autoAdd: true }, '2026-11-28')).toBeNull();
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

describe('PANT-04: low-stock fields', () => {
  const form = { name: 'Milk', unit: '', locationId: 'f', categoryId: '', addedAt: '2026-11-28', expiresAt: '', note: '', lowThreshold: '', autoAdd: true };

  it('AC1 the threshold text becomes a number: "1" is 1, "0,5" is 0.5, "0" is 0 and empty is null', () => {
    expect(toFields({ ...form, lowThreshold: '1' }, '2026-11-28')?.low_threshold).toBe(1);
    expect(toFields({ ...form, lowThreshold: '0,5' }, '2026-11-28')?.low_threshold).toBe(0.5);
    expect(toFields({ ...form, lowThreshold: '0' }, '2026-11-28')?.low_threshold).toBe(0);
    expect(toFields({ ...form, lowThreshold: '' }, '2026-11-28')?.low_threshold).toBeNull();
  });

  it('a negative or non-numeric threshold is invalid and cannot be saved', () => {
    for (const bad of ['-1', 'abc', '1.2345', '1,,2']) {
      expect(parseThreshold(bad)).toEqual({ ok: false });
      expect(toFields({ ...form, lowThreshold: bad }, '2026-11-28')).toBeNull();
    }
  });

  it('formFrom shows null as empty and a number as text; a new item has auto-add on', () => {
    expect(formFrom(item('1', 'A', 'f', { low_threshold: null, auto_add: false }), { locationId: '', today: '' })).toMatchObject({ lowThreshold: '', autoAdd: false });
    expect(formFrom(item('1', 'A', 'f', { low_threshold: 2.5, auto_add: true }), { locationId: '', today: '' }).lowThreshold).toBe('2.5');
    expect(formFrom(null, { locationId: 'f', today: '2026-11-28' })).toMatchObject({ lowThreshold: '', autoAdd: true });
  });

  it('isLow at the boundaries: equal and below are low, above and no threshold are not', () => {
    expect(isLow({ quantity: 1, low_threshold: 1 })).toBe(true);
    expect(isLow({ quantity: 0, low_threshold: 1 })).toBe(true);
    expect(isLow({ quantity: 1.5, low_threshold: 1 })).toBe(false);
    expect(isLow({ quantity: 0, low_threshold: null })).toBe(false);
  });

  it('AC1 create carries the threshold; AC2 switching auto-add off patches only auto_add; no quantity is ever sent', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields: { ...fields, low_threshold: 1 } });
    const before = (await db.pantry_item.get(id))!;
    expect(before).toMatchObject({ low_threshold: 1, auto_add: true });
    expect(await updateItem(db, deps, before, { ...fields, low_threshold: 1, auto_add: false })).toBe(true);
    const out = (await db.outbox.toArray()).map((r) => r.payload as { data: Record<string, unknown> });
    expect(out[0]!.data).toMatchObject({ low_threshold: 1, auto_add: true });
    expect(out[1]!.data).toEqual({ auto_add: false });
    expect(out.every((o) => !('quantity' in o.data))).toBe(true);
    await db.close();
  });

  it('changing only the threshold patches only low_threshold, and clearing it patches null', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createItem(db, deps, { householdId: 'h1', fields });
    await updateItem(db, deps, (await db.pantry_item.get(id))!, { ...fields, low_threshold: 2 });
    await updateItem(db, deps, (await db.pantry_item.get(id))!, { ...fields, low_threshold: null });
    const out = (await db.outbox.toArray()).map((r) => r.payload as { data: Record<string, unknown> });
    expect(out[1]!.data).toEqual({ low_threshold: 2 });
    expect(out[2]!.data).toEqual({ low_threshold: null });
    await db.close();
  });
});

describe('PANT-03: quick plus and minus', () => {
  const outboxOf = async (db: Awaited<ReturnType<typeof openHouseholdDb>>) =>
    (await db.outbox.toArray()).map((r) => r.payload as { op: string; row_id: string; data?: Record<string, unknown> });
  const seedItem = async (quantity: number) => {
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put(item('i1', 'Milk', 'f', { quantity }));
    return db;
  };

  it('AC2 consumeOne queues delta -1 used and the local quantity drops by one', async () => {
    const db = await seedItem(3);
    expect(await consumeOne(db, deps, 'i1')).toBe(true);
    expect((await outboxOf(db))[0]).toMatchObject({ op: 'delta', row_id: 'i1', data: { field: 'quantity', delta: -1, reason: 'used' } });
    expect((await db.pantry_item.get('i1'))?.quantity).toBe(2);
    await db.close();
  });

  it('AC3 addOne queues delta +1 added', async () => {
    const db = await seedItem(1);
    await addOne(db, deps, 'i1');
    expect((await outboxOf(db))[0]).toMatchObject({ op: 'delta', data: { delta: 1, reason: 'added' } });
    expect((await db.pantry_item.get('i1'))?.quantity).toBe(2);
    await db.close();
  });

  it('PANT-03: two consumeOne calls fired together at q = 1 write exactly one delta', async () => {
    const db = await seedItem(1);
    const onQueued = vi.fn();
    const results = await Promise.all([consumeOne(db, { ...deps, onQueued }, 'i1'), consumeOne(db, { ...deps, onQueued }, 'i1')]);
    expect(results.filter(Boolean)).toHaveLength(1);
    expect(await outboxOf(db)).toHaveLength(1);
    expect((await db.pantry_item.get('i1'))?.quantity).toBe(0);
    expect(onQueued).toHaveBeenCalledTimes(1);
    await db.close();
  });

  it('PANT-03: q = 1.3 consumed twice queues -1 then -0.3 and leaves 0, with no float drift', async () => {
    const db = await seedItem(1.3);
    await consumeOne(db, deps, 'i1');
    await consumeOne(db, deps, 'i1');
    expect((await outboxOf(db)).map((r) => r.data?.delta)).toEqual([-1, -0.3]);
    expect((await db.pantry_item.get('i1'))?.quantity).toBe(0);
    await db.close();
  });

  it('minus from 0.5 is -0.5 (to 0, not below), and at 0 it writes nothing', async () => {
    const db = await seedItem(0.5);
    await consumeOne(db, deps, 'i1');
    expect((await outboxOf(db))[0]!.data).toMatchObject({ delta: -0.5, reason: 'used' });
    expect((await db.pantry_item.get('i1'))?.quantity).toBe(0);
    expect(await consumeOne(db, deps, 'i1')).toBe(false);
    expect(await outboxOf(db)).toHaveLength(1);
    await db.close();
  });

  it('AC4 no outbox row carries a quantity key, and the delta row has op delta', async () => {
    const db = await seedItem(2);
    await consumeOne(db, deps, 'i1');
    await addOne(db, deps, 'i1');
    const out = await outboxOf(db);
    expect(out.map((o) => o.op)).toEqual(['delta', 'delta']);
    expect(out.every((o) => !('quantity' in (o.data ?? {})))).toBe(true);
    await db.close();
  });

  it('delete queues the discarded movement of -q first, then the delete, and zeroes the local quantity', async () => {
    const db = await seedItem(2.5);
    await deleteItem(db, deps, 'i1');
    const out = await outboxOf(db);
    expect(out.map((o) => o.op)).toEqual(['delta', 'delete']);
    expect(out[0]!.data).toMatchObject({ delta: -2.5, reason: 'discarded' });
    expect((await db.pantry_item.get('i1'))?.deleted_at).not.toBeNull();
    await db.close();
  });

  it('delete with quantity 0 queues no movement', async () => {
    const db = await seedItem(0);
    await deleteItem(db, deps, 'i1');
    expect((await outboxOf(db)).map((o) => o.op)).toEqual(['delete']);
    await db.close();
  });
});

describe('PANT-05: finishItem', () => {
  const outboxOf = async (db: Awaited<ReturnType<typeof openHouseholdDb>>) =>
    (await db.outbox.toArray()).map((r) => r.payload as { op: string; row_id: string; data?: Record<string, unknown> });
  const seedItem = async (quantity: number) => {
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put(item('i1', 'Milk', 'f', { quantity }));
    return db;
  };

  it('PANT-05: used queues a used movement of -q, then the delete', async () => {
    const db = await seedItem(2);
    await finishItem(db, deps, 'i1', 'used');
    const out = await outboxOf(db);
    expect(out.map((o) => o.op)).toEqual(['delta', 'delete']);
    expect(out[0]!.data).toMatchObject({ delta: -2, reason: 'used' });
    expect((await db.pantry_item.get('i1'))?.deleted_at).not.toBeNull();
    await db.close();
  });

  it('PANT-05: discarded queues a discarded movement of -q, then the delete', async () => {
    const db = await seedItem(2.5);
    await finishItem(db, deps, 'i1', 'discarded');
    const out = await outboxOf(db);
    expect(out.map((o) => o.op)).toEqual(['delta', 'delete']);
    expect(out[0]!.data).toMatchObject({ delta: -2.5, reason: 'discarded' });
    await db.close();
  });

  it('PANT-05: at quantity 0 or less no movement is queued, but the delete still is', async () => {
    for (const q of [0, -1]) {
      await Dexie.delete('abodenestly-h1');
      const db = await seedItem(q);
      await finishItem(db, deps, 'i1', 'used');
      expect((await outboxOf(db)).map((o) => o.op)).toEqual(['delete']);
      await db.close();
    }
  });
});
