import type { ListItem, PantryItem } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { restockDelta, restockFromListItem } from './Restock.ts';

let n = 0;
const deps = () => ({ uuid: () => `m${++n}`, now: () => '2026-02-01T00:00:00Z' });
const line = (over: Partial<ListItem> = {}) => ({ id: 'l1', quantity: 2, pantry_item_id: 'p1', ...over }) as ListItem;
const stock = (over: Partial<PantryItem> = {}) => ({ id: 'p1', household_id: 'h1', name: 'Eggs', quantity: 3, unit: null, deleted_at: null, ...over }) as PantryItem;

beforeEach(async () => {
  n = 0;
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-15: restock delta', () => {
  it('AC1: the delta is the list quantity', () => expect(restockDelta(line({ quantity: 2 }))).toBe(2));
  it('AC2: an empty quantity yields 1', () => {
    expect(restockDelta(line({ quantity: null }))).toBe(1);
    expect(restockDelta(line({ quantity: 0 }))).toBe(1);
  });
});

describe('PANT-15: restockFromListItem', () => {
  it('AC1/AC4: queues one restocked delta and the local quantity includes it', async () => {
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put(stock());
    expect(await restockFromListItem(db, deps(), line())).toBe(true);
    expect((await db.pantry_item.get('p1'))!.quantity).toBe(5);
    const out = await db.outbox.toArray();
    expect(out).toHaveLength(1);
    expect(out[0]!.payload).toMatchObject({ table: 'pantry_item', op: 'delta', row_id: 'p1', data: { field: 'quantity', delta: 2, reason: 'restocked' } });
    await db.close();
  });

  it('AC2: no quantity restocks 1', async () => {
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put(stock());
    await restockFromListItem(db, deps(), line({ quantity: null }));
    expect((await db.pantry_item.get('p1'))!.quantity).toBe(4);
    await db.close();
  });

  it('writes nothing without a live pantry item to restock', async () => {
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put(stock({ deleted_at: 'x' }));
    expect(await restockFromListItem(db, deps(), line())).toBe(false);
    expect(await restockFromListItem(db, deps(), line({ pantry_item_id: null }))).toBe(false);
    expect(await restockFromListItem(db, deps(), line({ pantry_item_id: 'nope' }))).toBe(false);
    expect(await db.outbox.count()).toBe(0);
    await db.close();
  });
});
