import type { Location, PantryItem } from '@abodenestly/contract';
import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useDebounced } from '../ui/useDebounced.ts';
import { SEARCH_DEBOUNCE_MS } from '../core/Search.tsx';
import { itemRows } from './Items.ts';
import { filterItems } from './PantryFilter.ts';

const item = (id: string, name: string, location_id: string | null) =>
  ({ id, household_id: 'h1', name, location_id, quantity: 1, deleted_at: null }) as PantryItem;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const locations = [loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer')];
const items = [item('1', 'Milk', 'f'), item('2', 'Crème fraîche', 'f'), item('3', 'Peas', 'z'), item('4', 'Oat milk', 'z')];
const names = (xs: PantryItem[]) => xs.map((i) => i.name);

describe('PANT-06: pantry filter', () => {
  it('PANT-06: AC1 matches by name ignoring case, accents and surrounding spaces; an empty query keeps everything', () => {
    expect(names(filterItems(items, '  MILK '))).toEqual(['Milk', 'Oat milk']);
    expect(names(filterItems(items, 'creme'))).toEqual(['Crème fraîche']);
    expect(names(filterItems(items, 'crème fraiche'))).toEqual(['Crème fraîche']);
    expect(filterItems(items, '   ')).toBe(items);
    expect(filterItems(items, 'zzz')).toEqual([]);
  });

  it('PANT-06: AC2 the location filter drops the other locations', () => {
    const groups = itemRows(items, locations, 'f');
    expect(groups.map((g) => g.name)).toEqual(['Fridge']);
  });

  it('PANT-06: combined: query plus place', () => {
    const groups = itemRows(filterItems(items, 'milk'), locations, 'z');
    expect(groups.map((g) => [g.name, names(g.items)])).toEqual([['Freezer', ['Oat milk']]]);
    expect(itemRows(filterItems(items, 'milk'), locations, null).map((g) => g.name)).toEqual(['Fridge', 'Freezer']);
    expect(itemRows(filterItems(items, 'peas'), locations, 'f')[0]!.items).toEqual([]);
  });
});

describe('PANT-06: useDebounced timing', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('PANT-06: AC1 the value changes only after 150 ms', () => {
    expect(SEARCH_DEBOUNCE_MS).toBe(150);
    const { result, rerender } = renderHook(({ v }) => useDebounced(v, SEARCH_DEBOUNCE_MS), { initialProps: { v: '' } });
    rerender({ v: 'mi' });
    act(() => void vi.advanceTimersByTime(149));
    expect(result.current).toBe('');
    act(() => void vi.advanceTimersByTime(1));
    expect(result.current).toBe('mi');
  });
});
