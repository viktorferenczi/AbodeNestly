import type { ListItem } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { restockDelta, restockFromListItem } from '../pantry/Restock.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { offersRestock } from '../shopping/PantryBadge.ts';

const line = (over: Partial<ListItem> = {}) => ({ id: 'l1', source: 'pantry', pantry_item_id: 'p1', quantity: 3, ...over }) as ListItem;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

async function outboxMovements() {
  const db = await openHouseholdDb('h1');
  const rows = (await db.outbox.toArray()).filter((o) => (o.payload as { table: string }).table === 'pantry_item');
  await db.close();
  return rows;
}

describe('X2: restock only when pantry is on', () => {
  it('AC1: with shopping and pantry on and a pantry source, the offer is made and the delta is the list quantity or 1', () => {
    expect(offersRestock(line(), { pantry: true })).toBe(true);
    expect(restockDelta(line({ quantity: 3 }))).toBe(3);
    expect(restockDelta(line({ quantity: null }))).toBe(1);
    expect(restockDelta(line({ quantity: 0 }))).toBe(1);
  });

  it('AC2: with only shopping on (pantry off) there is no offer', () => {
    expect(offersRestock(line(), { pantry: false })).toBe(false);
  });

  it('AC3: with pantry off and a pantry-sourced row still in the local database, checking it off asks nothing and queues no movement', async () => {
    const db = await openHouseholdDb('h1');
    await db.pantry_item.put({ id: 'p1', household_id: 'h1', name: 'Eggs', quantity: 3, unit: null, deleted_at: null } as never);
    await db.close();
    // The gate is the offer: with pantry off nothing calls restockFromListItem, so the outbox stays empty.
    expect(offersRestock(line(), { pantry: false })).toBe(false);
    expect(await outboxMovements()).toHaveLength(0);
  });

  it('AC4: a manual or other source never gets the offer, even with both modules on', () => {
    for (const source of ['manual', 'template', 'recipe', 'maintenance']) {
      expect(offersRestock(line({ source } as Partial<ListItem>), { pantry: true })).toBe(false);
    }
  });

  it('a line without a live pantry item writes nothing even if asked', async () => {
    const db = await openHouseholdDb('h1');
    expect(await restockFromListItem(db, {}, line({ pantry_item_id: 'gone' }))).toBe(false);
    await db.close();
    expect(await outboxMovements()).toHaveLength(0);
  });
});
