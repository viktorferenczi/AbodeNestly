import { describe, expect, it } from 'vitest';
import { aisleRows, DRAG_SAMPLES, moveTarget, nameLookup, planMove, sortByAisle } from './AisleOrder.ts';

const item = (name: string, created_at: string) => ({ name, created_at });
const order = (store_id: string, name_key: string, mean_position: number, samples = 1) => ({ store_id, name_key, mean_position, samples });

describe('SHOP-06: sortByAisle', () => {
  const items = [item('Milk', '2026-01-01T00:00:01Z'), item('Bread', '2026-01-01T00:00:02Z'), item('Eggs', '2026-01-01T00:00:03Z')];

  it('AC1 sorts by ascending mean_position', () => {
    const out = sortByAisle(items, [order('s1', 'milk', 5), order('s1', 'bread', 1), order('s1', 'eggs', 3)], 's1');
    expect(out.map((i) => i.name)).toEqual(['Bread', 'Eggs', 'Milk']);
  });

  it('AC2 an item with no order row for that store sorts at the bottom, oldest first', () => {
    const more = [...items, item('Apples', '2026-01-01T00:00:00Z')];
    const out = sortByAisle(more, [order('s1', 'eggs', 9)], 's1');
    expect(out.map((i) => i.name)).toEqual(['Eggs', 'Apples', 'Milk', 'Bread']);
  });

  it('AC2 only the list store\'s rows count: another store\'s order is ignored', () => {
    const out = sortByAisle(items, [order('s2', 'eggs', 0), order('s1', 'milk', 1)], 's1');
    expect(out.map((i) => i.name)).toEqual(['Milk', 'Bread', 'Eggs']);
  });

  it('AC3 a list without a store keeps insertion order and ignores learned rows', () => {
    const out = sortByAisle([items[2]!, items[0]!, items[1]!], [order('s1', 'eggs', 0)], null);
    expect(out.map((i) => i.name)).toEqual(['Milk', 'Bread', 'Eggs']);
  });

  it('matches the name_key the way the database does: case and inner spaces do not matter', () => {
    const out = sortByAisle([item('  Oat   Milk', '2026-01-01T00:00:01Z'), item('Bread', '2026-01-01T00:00:02Z')], [order('s1', 'oat milk', 0)], 's1');
    expect(out.map((i) => i.name.trim())).toEqual(['Oat   Milk', 'Bread']);
  });

  it('equal positions keep oldest first, so every device shows the same order', () => {
    const out = sortByAisle(items, [order('s1', 'milk', 2), order('s1', 'bread', 2), order('s1', 'eggs', 2)], 's1');
    expect(out.map((i) => i.name)).toEqual(['Milk', 'Bread', 'Eggs']);
  });

  it('does not change the array it is given', () => {
    const copy = [...items];
    sortByAisle(items, [order('s1', 'eggs', 0)], 's1');
    expect(items).toEqual(copy);
  });
});

describe('SHOP-06: aisleRows and nameLookup', () => {
  it('lists one store\'s rows first stop first, with the typed name when it is known', () => {
    const names = nameLookup([item('Oat Milk', '2026-01-01T00:00:01Z'), item('oat milk', '2026-01-02T00:00:01Z')]);
    const rows = aisleRows([order('s1', 'oat milk', 4, 3), order('s1', 'rice', 1), order('s2', 'beans', 0)], 's1', names);
    expect(rows).toEqual([
      { nameKey: 'rice', name: 'rice', meanPosition: 1, samples: 1 },
      { nameKey: 'oat milk', name: 'oat milk', meanPosition: 4, samples: 3 },
    ]);
  });

  it('nameLookup keeps the most recent spelling', () => {
    expect(nameLookup([item('Milk', '2026-01-01T00:00:00Z'), item('MILK', '2026-02-01T00:00:00Z')]).get('milk')).toBe('MILK');
  });
});

describe('SHOP-06: drag target', () => {
  it('AC4 a drag samples 5 (DESIGN C5)', () => {
    expect(DRAG_SAMPLES).toBe(5);
  });

  it('moveTarget is the new index, or null when nothing moves or the index is out of range', () => {
    expect(moveTarget(0, 2, 3)).toBe(2);
    expect(moveTarget(2, 0, 3)).toBe(0);
    expect(moveTarget(1, 1, 3)).toBeNull();
    expect(moveTarget(1, 3, 3)).toBeNull();
    expect(moveTarget(-1, 0, 3)).toBeNull();
  });
});

describe('SHOP-06: planMove', () => {
  const rows = (...p: number[]) => p.map((meanPosition, i) => ({ nameKey: `k${i}`, name: `K${i}`, meanPosition, samples: 1 }));
  const landed = (r: ReturnType<typeof rows>, from: number, to: number) => {
    const plan = new Map(planMove(r, from, to).map((w) => [w.nameKey, w.position]));
    return r
      .map((x) => ({ k: x.nameKey, p: plan.get(x.nameKey) ?? x.meanPosition }))
      .sort((a, b) => a.p - b.p || a.k.localeCompare(b.k))
      .map((x) => x.k);
  };

  it('puts the row between its new neighbours with one write', () => {
    expect(planMove(rows(0, 1, 2), 0, 1)).toEqual([{ nameKey: 'k0', position: 1.5 }]);
    expect(planMove(rows(10, 20, 30), 0, 2)).toEqual([{ nameKey: 'k0', position: 31 }]);
    expect(planMove(rows(10, 20, 30), 2, 0)).toEqual([{ nameKey: 'k2', position: 9 }]);
  });

  it('lands at the target index for every move over positions with gaps, ties and fractions', () => {
    for (const r of [rows(0, 1, 2, 3), rows(10, 20, 30, 40), rows(1, 1, 1, 1), rows(0, 0.5, 0.75, 3)]) {
      for (let from = 0; from < r.length; from++) {
        for (let to = 0; to < r.length; to++) {
          if (from === to) continue;
          const expected = r.map((x) => x.nameKey).filter((k) => k !== `k${from}`);
          expected.splice(to, 0, `k${from}`);
          expect(landed(r, from, to)).toEqual(expected);
        }
      }
    }
  });

  it('renumbers the rows whose position is not their index when the neighbours tie', () => {
    expect(planMove(rows(1, 1, 1), 0, 1)).toEqual([
      { nameKey: 'k1', position: 0 },
      { nameKey: 'k2', position: 2 },
    ]);
  });
});
