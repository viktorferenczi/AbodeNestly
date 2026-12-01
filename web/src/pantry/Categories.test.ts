import type { Category } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { categoryRows, isDefaultsOnly, parseShelfDays, shelfLabel, suggestExpiry, validateCategoryName } from './Categories.ts';

const cat = (id: string, name: string, days: number | null = null, deleted_at: string | null = null) =>
  ({ id, household_id: 'h1', name, default_shelf_days: days, deleted_at }) as Category;
const DEFAULTS = ['Dairy', 'Meat', 'Fish', 'Fruit & veg', 'Bakery', 'Frozen', 'Dry goods', 'Tins & jars', 'Drinks', 'Other'];

describe('PANT-08: suggestExpiry', () => {
  it('AC1 adds the shelf days to the added date', () => {
    expect(suggestExpiry('2026-12-01', 5)).toBe('2026-12-06');
  });
  it('crosses a month and a year end', () => {
    expect(suggestExpiry('2026-12-30', 5)).toBe('2027-01-04');
    expect(suggestExpiry('2027-02-27', 3)).toBe('2027-03-02');
  });
  it('counts calendar days across a DST change', () => {
    expect(suggestExpiry('2026-03-28', 2)).toBe('2026-03-30');
    expect(suggestExpiry('2026-10-24', 2)).toBe('2026-10-26');
  });
  it('AC2 no shelf life, or a bad date, gives no suggestion', () => {
    expect(suggestExpiry('2026-12-01', null)).toBeNull();
    expect(suggestExpiry('', 5)).toBeNull();
  });
});

describe('PANT-08: parseShelfDays', () => {
  it('empty is null', () => {
    expect(parseShelfDays('')).toBeNull();
    expect(parseShelfDays('  ')).toBeNull();
  });
  it('accepts 1 to 3650 as whole days', () => {
    expect(parseShelfDays('1')).toBe(1);
    expect(parseShelfDays(' 5 ')).toBe(5);
    expect(parseShelfDays('3650')).toBe(3650);
  });
  it('rejects 0, 3651, decimals and text', () => {
    for (const bad of ['0', '3651', '2.5', '2,5', 'abc', '-1']) expect(parseShelfDays(bad)).toBe('invalid');
  });
});

describe('PANT-08: validateCategoryName', () => {
  const all = [cat('a', 'Dairy'), cat('b', 'Gone', null, '2026-11-01T00:00:00Z')];
  it('empty and blank', () => {
    expect(validateCategoryName('', all)).toBe('empty');
    expect(validateCategoryName('   ', all)).toBe('empty');
  });
  it('a duplicate ignores case and whitespace; a deleted name is free', () => {
    expect(validateCategoryName(' dairy ', all)).toBe('duplicate');
    expect(validateCategoryName('Gone', all)).toBeNull();
  });
  it('keeping its own name while editing is fine', () => {
    expect(validateCategoryName('Dairy', all, 'a')).toBeNull();
  });
});

describe('PANT-08: rows and defaults-only', () => {
  it('sorts live rows by name ignoring case and labels the shelf life', () => {
    const rows = categoryRows([cat('1', 'bakery', 4), cat('2', 'Apples', 1), cat('3', 'Dry', null), cat('4', 'Zed', 2, '2026-11-01T00:00:00Z')]);
    expect(rows.map((r) => [r.name, r.label])).toEqual([
      ['Apples', '1 day'],
      ['bakery', '4 days'],
      ['Dry', 'No shelf life'],
    ]);
    expect(shelfLabel(7)).toBe('7 days');
  });
  it('isDefaultsOnly is true for exactly the ten seeded names', () => {
    expect(isDefaultsOnly(DEFAULTS.map((n, i) => cat(String(i), n)))).toBe(true);
  });
  it('an added, renamed or missing category makes it custom; a deleted extra does not count', () => {
    const base = DEFAULTS.map((n, i) => cat(String(i), n));
    expect(isDefaultsOnly([...base, cat('x', 'Leftovers', 3)])).toBe(false);
    expect(isDefaultsOnly(base.slice(1))).toBe(false);
    expect(isDefaultsOnly([...base.slice(1), cat('x', 'Leftovers')])).toBe(false);
    expect(isDefaultsOnly([...base, cat('x', 'Leftovers', 3, '2026-11-01T00:00:00Z')])).toBe(true);
    expect(isDefaultsOnly([])).toBe(false);
  });
});
