import type { PantryItem, PantryMovement } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { barHeights, perWeekLabel, restockedLabel, usageModel } from './Usage.ts';

const NOW = new Date('2026-12-14T12:00:00.000Z');
const daysAgo = (n: number) => new Date(NOW.getTime() - n * 86_400_000).toISOString();
const item = (id: string, name: string, over: Partial<PantryItem> = {}) =>
  ({ id, household_id: 'h1', name, name_key: name.toLowerCase(), unit: null, deleted_at: null, ...over }) as PantryItem;
const mv = (id: string, itemId: string, delta: number, reason: PantryMovement['reason'], at: string, over: Partial<PantryMovement> = {}) =>
  ({ id, household_id: 'h1', pantry_item_id: itemId, delta, reason, actor_id: null, created_at: at, deleted_at: null, ...over }) as PantryMovement;

const milk = item('i1', 'Milk', { unit: 'l' });
const twoWeeks = [
  mv('m1', 'i1', 10, 'added', daysAgo(14)),
  mv('m2', 'i1', -2, 'used', daysAgo(14)),
  mv('m3', 'i1', -3, 'used', daysAgo(3)),
];

describe('PANT-11: usageModel', () => {
  it('PANT-11: AC1 under two weeks of movements is insufficient-data, and so is none at all', () => {
    expect(usageModel([milk], [mv('m1', 'i1', -1, 'used', daysAgo(13))], NOW)).toEqual({ state: 'insufficient-data', rows: [] });
    expect(usageModel([milk], [], NOW).state).toBe('insufficient-data');
  });

  it('PANT-11: AC2 per_week is the used quantity over the weeks of history, matching the server fixture', () => {
    const model = usageModel([milk], twoWeeks, NOW);
    expect(model.state).toBe('populated');
    // 5 used over exactly 14 days: 2.5 a week. The added movement is stock, not use.
    expect(model.rows[0]).toMatchObject({ name_key: 'milk', name: 'Milk', unit: 'l', per_week: 2.5, last_restocked: daysAgo(14).slice(0, 10) });
  });

  it('PANT-11: AC3 eight weekly bars, oldest first, from the used movements of the last 8 weeks', () => {
    const [row] = usageModel([milk], twoWeeks, NOW).rows;
    expect(row!.bars).toHaveLength(8);
    // 14 days ago falls in the second-newest week, 3 days ago in the newest.
    expect(row!.bars).toEqual([0, 0, 0, 0, 0, 0, 2, 3]);
  });

  it('PANT-11: discards and adjustments are not use, and a deleted movement or item is ignored', () => {
    const rows = usageModel(
      [milk, item('i2', 'Gone', { deleted_at: daysAgo(1) })],
      [...twoWeeks, mv('m4', 'i1', -4, 'discarded', daysAgo(2)), mv('m5', 'i1', -4, 'used', daysAgo(2), { deleted_at: daysAgo(1) }), mv('m6', 'i2', -9, 'used', daysAgo(2))],
      NOW,
    ).rows;
    expect(rows.map((r) => [r.name_key, r.per_week])).toEqual([['milk', 2.5]]);
  });

  it('PANT-11: history older than 8 weeks is averaged over 8 weeks, not over the days since the last use', () => {
    const rows = usageModel([milk], [mv('m1', 'i1', 10, 'added', daysAgo(90)), mv('m2', 'i1', -8, 'used', daysAgo(5))], NOW).rows;
    expect(rows[0]!.per_week).toBe(1);
  });

  it('PANT-11: items of one name are one row, an unused item reads 0, and the busiest comes first', () => {
    const rows = usageModel(
      [item('i1', 'Rice', { unit: 'kg' }), item('i2', 'Rice', { unit: 'kg' }), item('i3', 'Salt')],
      [mv('a', 'i1', -2, 'used', daysAgo(14)), mv('b', 'i2', -2, 'used', daysAgo(7))],
      NOW,
    ).rows;
    expect(rows.map((r) => [r.name_key, r.per_week, r.last_restocked])).toEqual([
      ['rice', 2, null],
      ['salt', 0, null],
    ]);
  });
});

describe('PANT-11: labels', () => {
  it('PANT-11: barHeights scales to the busiest week and a quiet row stays flat', () => {
    expect(barHeights([0, 1, 2, 4])).toEqual([0, 25, 50, 100]);
    expect(barHeights([0, 0])).toEqual([0, 0]);
  });

  it('PANT-11: figure and restock captions', () => {
    expect(perWeekLabel(2.5, 'l')).toMatch(/^2[.,]5 l \/ week$/);
    expect(perWeekLabel(0, null)).toBe('0 / week');
    expect(restockedLabel(null)).toBe('Never restocked');
    expect(restockedLabel('2026-11-30')).toMatch(/^Last restocked .*30/);
  });
});
