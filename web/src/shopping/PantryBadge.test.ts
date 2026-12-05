import Dexie from 'dexie';
import type { ListItem } from '@abodenestly/contract';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { answerRestock, offersRestock, PANTRY_BADGE, pantryBadge } from './PantryBadge.ts';

const row = (source: ListItem['source']) => ({ id: 'i1', name: 'Milk', source }) as ListItem;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('SHOP-16: pantry badge rules', () => {
  it('AC1: a pantry-sourced item gets the badge while pantry is on', () => {
    expect(pantryBadge(row('pantry'), { pantry: true })).toBe(PANTRY_BADGE);
    expect(offersRestock(row('pantry'), { pantry: true })).toBe(true);
  });

  it('other sources never get the badge or the prompt', () => {
    for (const s of ['manual', 'maintenance', 'template', 'recipe'] as const) {
      expect(pantryBadge(row(s), { pantry: true })).toBeUndefined();
      expect(offersRestock(row(s), { pantry: true })).toBe(false);
    }
  });

  it('AC4: pantry off hides the badge and the prompt', () => {
    expect(pantryBadge(row('pantry'), { pantry: false })).toBeUndefined();
    expect(offersRestock(row('pantry'), { pantry: false })).toBe(false);
  });

  it('AC3: No writes no pantry movement and enqueues nothing', async () => {
    const db = await openHouseholdDb('h1');
    const onRestock = vi.fn();
    answerRestock('no', row('pantry'), onRestock);
    expect(onRestock).not.toHaveBeenCalled();
    expect(await db.outbox.count()).toBe(0);
    await db.close();
  });

  it('Yes hands the item to X2', () => {
    const onRestock = vi.fn();
    const item = row('pantry');
    answerRestock('yes', item, onRestock);
    expect(onRestock).toHaveBeenCalledWith(item);
  });
});
