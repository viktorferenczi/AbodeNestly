import type { PantryItem } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { eatSoonGroups } from './EatSoon.ts';

const today = '2026-11-29';
const item = (id: string, name: string, expires_at: string | null, over: Partial<PantryItem> = {}) =>
  ({ id, household_id: 'h1', name, location_id: 'f', quantity: 1, unit: null, expires_at, deleted_at: null, ...over }) as PantryItem;
const ids = (key: string, items: PantryItem[]) => eatSoonGroups(items, today).find((g) => g.key === key)?.items.map((i) => i.id);

describe('PANT-05: eat-soon grouping', () => {
  it('PANT-05: AC1 an item expiring tomorrow is under Tomorrow', () => {
    const groups = eatSoonGroups([item('a', 'Milk', '2026-11-30')], today);
    expect(groups.map((g) => [g.title, g.items.map((i) => i.id)])).toEqual([['Tomorrow', ['a']]]);
  });

  it('PANT-05: AC2 day 8 is excluded and day 7 is included under This week', () => {
    const items = [item('d7', 'Seven', '2026-12-06'), item('d8', 'Eight', '2026-12-07'), item('d2', 'Two', '2026-12-01')];
    expect(ids('week', items)).toEqual(['d2', 'd7']);
    expect(eatSoonGroups(items, today).flatMap((g) => g.items.map((i) => i.id))).not.toContain('d8');
  });

  it('PANT-05: today and already expired items are under Today', () => {
    expect(ids('today', [item('t', 'Now', today), item('e', 'Old', '2026-11-20')])).toEqual(['e', 't']);
  });

  it('PANT-05: items with no expiry and deleted items are excluded; empty groups are left out', () => {
    const groups = eatSoonGroups([item('n', 'None', null), item('x', 'Gone', '2026-11-30', { deleted_at: '2026-11-01T00:00:00Z' })], today);
    expect(groups).toEqual([]);
  });

  it('PANT-05: items are ordered by expiry, then by name ignoring case', () => {
    const items = [item('c', 'cheese', '2026-12-03'), item('b', 'Bread', '2026-12-03'), item('a', 'Zucchini', '2026-12-02')];
    expect(ids('week', items)).toEqual(['a', 'b', 'c']);
  });
});
