import type { ListItem } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { sortByAisle } from './AisleOrder.ts';
import { drainOrders, moveItem, reorderPlan } from './Reorder.ts';

const item = (id: string, name: string, n: number, manual: number | null = null) =>
  ({ id, household_id: 'h1', list_id: 'a', name, name_key: name.toLowerCase(), checked: false, manual_position: manual, deleted_at: null, created_at: `2026-01-01T00:00:0${n}Z` }) as ListItem;
const items = [item('i1', 'Milk', 1), item('i2', 'Bread', 2), item('i3', 'Eggs', 3)];
const deps = { uuid: (() => { let n = 0; return () => `m${++n}`; })(), now: () => '2026-02-01T00:00:00Z' };

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('SHOP-07: reorderPlan', () => {
  it('AC2 the moved row takes the drop index and the rows between shift by one', () => {
    expect(reorderPlan(items, 0, 2)).toEqual([
      { id: 'i2', position: 0 },
      { id: 'i3', position: 1 },
      { id: 'i1', position: 2 },
    ]);
  });

  it('writes nothing for rows that already hold their index', () => {
    const manual = [item('i1', 'Milk', 1, 0), item('i2', 'Bread', 2, 1), item('i3', 'Eggs', 3, 2)];
    expect(reorderPlan(manual, 1, 2)).toEqual([
      { id: 'i3', position: 1 },
      { id: 'i2', position: 2 },
    ]);
  });

  it('a no-op or out-of-range move plans nothing', () => {
    expect(reorderPlan(items, 1, 1)).toEqual([]);
    expect(reorderPlan(items, 0, 9)).toEqual([]);
  });
});

describe('SHOP-07: sort puts dragged rows first', () => {
  it('manual_position wins over learned order; rows without one follow', () => {
    const rows = [item('i1', 'Milk', 1), item('i2', 'Bread', 2, 1), item('i3', 'Eggs', 3, 0)];
    const out = sortByAisle(rows, [{ store_id: 's1', name_key: 'milk', mean_position: 0 }], 's1');
    expect(out.map((r) => r.name)).toEqual(['Eggs', 'Bread', 'Milk']);
  });
});

describe('SHOP-07: moveItem', () => {
  it('AC2/AC3 sets manual_position, queues one upsert per changed row and teaches the store with samples 5', async () => {
    const db = await openHouseholdDb('h1');
    await db.list_item.bulkPut(items);
    await moveItem(db, deps, { householdId: 'h1', storeId: 's1', items, from: 0, to: 2 });
    expect((await db.list_item.get('i1'))?.manual_position).toBe(2);
    const queued = (await db.outbox.toArray()).map((o) => o.payload);
    expect(queued).toHaveLength(3);
    expect(queued).toContainEqual(expect.objectContaining({ table: 'list_item', op: 'upsert', row_id: 'i1', data: { manual_position: 2 } }));
    expect(await db.order_queue.toArray()).toEqual([{ household_id: 'h1', store_id: 's1', name_key: 'milk', mean_position: 2, samples: 5 }]);
    await db.close();
  });

  it('AC3 a list without a store teaches nothing', async () => {
    const db = await openHouseholdDb('h1');
    await db.list_item.bulkPut(items);
    await moveItem(db, deps, { householdId: 'h1', storeId: null, items, from: 2, to: 0 });
    expect(await db.order_queue.count()).toBe(0);
    expect(await db.outbox.count()).toBe(3);
    await db.close();
  });
});

describe('SHOP-07: drainOrders', () => {
  it('AC4 keeps the teach while offline and sends it once, then empties the queue, after reconnect', async () => {
    const db = await openHouseholdDb('h1');
    await db.list_item.bulkPut(items);
    await moveItem(db, deps, { householdId: 'h1', storeId: 's1', items, from: 0, to: 1 });
    const client = new FakeAuthClient({ user: { id: 'u1' } });
    client.storeItemOrderError = { code: 'network', message: 'offline' } as never;
    await drainOrders(db, client, 'h1');
    expect(await db.order_queue.count()).toBe(1);
    client.storeItemOrderError = null;
    await drainOrders(db, client, 'h1');
    expect(client.upsertStoreItemOrderCalls.at(-1)).toEqual({ household_id: 'h1', store_id: 's1', name_key: 'milk', mean_position: 1, samples: 5 });
    expect(await db.order_queue.count()).toBe(0);
    await db.close();
  });
});
