import type { Location } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { countLabel, createLocation, isDefaultsOnly, itemsIn, locationRows, renameLocation, validateLocationName } from './Locations.ts';

const loc = (id: string, name: string, kind: Location['kind'], over: Partial<Location> = {}) =>
  ({ id, household_id: 'h1', name, kind, deleted_at: null, ...over }) as Location;
const seeds = [loc('p', 'Pantry', 'pantry'), loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer')];
const deps = { uuid: (() => { let n = 0; return () => `m${++n}`; })(), now: () => '2026-11-28T10:00:00.000Z' };

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-01: location model', () => {
  it('locationRows puts the defaults first in kind order, then others by name, and counts live items', () => {
    const rows = locationRows(
      [...seeds, loc('o2', 'garage', 'other'), loc('o1', 'Attic', 'other'), loc('d', 'Gone', 'other', { deleted_at: '2026-01-01T00:00:00Z' })],
      [
        { location_id: 'f' },
        { location_id: 'f' },
        { location_id: 'f', deleted_at: '2026-01-01T00:00:00Z' },
        { location_id: 'o1' },
        { location_id: 'zz' },
        {},
      ],
    );
    expect(rows.map((r) => [r.name, r.count])).toEqual([
      ['Fridge', 2],
      ['Freezer', 0],
      ['Pantry', 0],
      ['Attic', 1],
      ['garage', 0],
    ]);
  });

  it('countLabel shows nothing for 0', () => {
    expect([countLabel(0), countLabel(1), countLabel(3)]).toEqual([null, '1 item', '3 items']);
  });

  it('isDefaultsOnly is true for the three seeds and false once an other row exists', () => {
    expect(isDefaultsOnly(seeds)).toBe(true);
    expect(isDefaultsOnly([])).toBe(true);
    expect(isDefaultsOnly([...seeds, loc('o', 'Garage', 'other')])).toBe(false);
    expect(isDefaultsOnly([...seeds, loc('o', 'Gone', 'other', { deleted_at: '2026-01-01T00:00:00Z' })])).toBe(true);
    expect(isDefaultsOnly([...seeds, loc('f2', 'Garage fridge', 'fridge')])).toBe(false);
  });

  it('validateLocationName', () => {
    const all = [...seeds, loc('d', 'Old', 'other', { deleted_at: '2026-01-01T00:00:00Z' })];
    expect(validateLocationName('', all)).toBe('empty');
    expect(validateLocationName('   ', all)).toBe('empty');
    expect(validateLocationName(' fridge ', all)).toBe('duplicate');
    expect(validateLocationName('Fridge', all, 'f')).toBeNull();
    expect(validateLocationName('Old', all)).toBeNull();
    expect(validateLocationName('Garage shelf', all)).toBeNull();
  });

  it('itemsIn filters by location id and drops deleted items; null means all', () => {
    const items = [
      { id: '1', location_id: 'f', deleted_at: null },
      { id: '2', location_id: 'z', deleted_at: null },
      { id: '3', location_id: 'f', deleted_at: '2026-01-01T00:00:00Z' },
    ];
    expect(itemsIn(items, 'f').map((i) => i.id)).toEqual(['1']);
    expect(itemsIn(items, null).map((i) => i.id)).toEqual(['1', '2']);
    expect(itemsIn(items, 'none')).toEqual([]);
  });
});

describe('PANT-01: location writes', () => {
  it('AC4 createLocation while offline writes the local row and exactly one outbox upsert, with no network call', async () => {
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    let fetched = 0;
    const realFetch = globalThis.fetch;
    globalThis.fetch = (() => {
      fetched++;
      return Promise.reject(new Error('offline'));
    }) as typeof fetch;
    const db = await openHouseholdDb('h1');
    const id = await createLocation(db, deps, { householdId: 'h1', name: '  Garage shelf ' });
    expect(await db.location.get(id)).toMatchObject({ name: 'Garage shelf', kind: 'other', household_id: 'h1', deleted_at: null });
    const out = await db.outbox.toArray();
    expect(out).toHaveLength(1);
    expect(out[0]!.payload).toMatchObject({ table: 'location', op: 'upsert', row_id: id });
    expect((out[0]!.payload as { data: Record<string, unknown> }).data).toMatchObject({ name: 'Garage shelf', kind: 'other' });
    expect(fetched).toBe(0);
    globalThis.fetch = realFetch;
    Object.defineProperty(navigator, 'onLine', { value: true, configurable: true });
    await db.close();
  });

  it('createLocation keeps the chosen kind', async () => {
    const db = await openHouseholdDb('h1');
    const id = await createLocation(db, deps, { householdId: 'h1', name: 'Wine fridge', kind: 'fridge' });
    expect((await db.location.get(id))!.kind).toBe('fridge');
    await db.close();
  });

  it('renameLocation queues a patch carrying only name', async () => {
    const db = await openHouseholdDb('h1');
    await db.location.put(loc('f', 'Fridge', 'fridge'));
    await renameLocation(db, deps, 'f', ' Big fridge ');
    expect(await db.location.get('f')).toMatchObject({ name: 'Big fridge', kind: 'fridge' });
    const out = await db.outbox.toArray();
    expect(out).toHaveLength(1);
    expect(out[0]!.payload).toMatchObject({ table: 'location', op: 'upsert', row_id: 'f', data: { name: 'Big fridge' } });
    expect((out[0]!.payload as { data: Record<string, unknown> }).data).toEqual({ name: 'Big fridge' });
    await db.close();
  });
});
