import type { House } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { emptyForm, formOf, liveHouses, saveHouse, validateHouse } from './House.ts';

const row = (id: string, over: Partial<House> = {}) =>
  ({ id, household_id: 'h1', name: id, address: null, build_year: null, notes: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', ...over }) as House;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-01: house rules', () => {
  it('needs a name and a four-digit build year when one is given', () => {
    expect(validateHouse(emptyForm)).toEqual({ name: 'empty' });
    expect(validateHouse({ ...emptyForm, name: 'Home', buildYear: '1987' })).toEqual({});
    expect(validateHouse({ ...emptyForm, name: 'Home', buildYear: '87' })).toEqual({ buildYear: 'year' });
    expect(validateHouse({ ...emptyForm, name: 'Home', buildYear: '0999' })).toEqual({ buildYear: 'year' });
  });

  it('lists live houses oldest first', () => {
    const out = liveHouses([row('b', { created_at: '2026-02-01T00:00:00Z' }), row('a'), row('c', { deleted_at: '2026-03-01T00:00:00Z' })]);
    expect(out.map((h) => h.id)).toEqual(['a', 'b']);
  });

  it('formOf shows empty strings for missing values', () => {
    expect(formOf(row('a'))).toEqual({ name: 'a', address: '', buildYear: '', notes: '' });
  });

  it('AC4 offline: an edit is kept locally and queues exactly one upsert', async () => {
    const db = await openHouseholdDb('h1');
    await db.house.put(row('x1', { name: 'Old' }));
    await saveHouse(db, { now: () => '2026-12-01T00:00:00Z', uuid: () => 'm1' }, { householdId: 'h1', id: 'x1', form: { ...emptyForm, name: 'New name' } });
    expect((await db.house.get('x1'))?.name).toBe('New name');
    const out = await db.outbox.toArray();
    expect(out).toHaveLength(1);
    expect(out[0]!.payload).toMatchObject({ table: 'house', op: 'upsert', row_id: 'x1', data: { name: 'New name', address: null, build_year: null, notes: null } });
    await db.close();
  });

  it('AC2: a new house carries every field', async () => {
    const db = await openHouseholdDb('h1');
    const id = await saveHouse(db, { now: () => '2026-12-01T00:00:00Z', uuid: () => 'new1' }, {
      householdId: 'h1',
      form: { name: ' Home ', address: '1 Main St', buildYear: '1987', notes: 'Roof 2015' },
    });
    expect(await db.house.get(id)).toMatchObject({ name: 'Home', address: '1 Main St', build_year: 1987, notes: 'Roof 2015', household_id: 'h1' });
    await db.close();
  });
});
