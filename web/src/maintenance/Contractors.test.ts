import type { Contractor } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { contractorFormOf, emptyContractorForm, liveContractors, mailHref, saveContractor, telHref, validateContractor } from './Contractors.ts';

const row = (id: string, over: Partial<Contractor> = {}) =>
  ({ id, household_id: 'h1', name: id, trade: null, phone: null, email: null, notes: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over }) as Contractor;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-09: contractor rules', () => {
  it('needs a name, and an email only has to look like one when given', () => {
    expect(validateContractor(emptyContractorForm)).toEqual({ name: 'empty' });
    expect(validateContractor({ ...emptyContractorForm, name: 'Joe', email: 'joe@' })).toEqual({ email: 'email' });
    expect(validateContractor({ ...emptyContractorForm, name: 'Joe', email: 'joe@example.com', phone: 'any text' })).toEqual({});
  });

  it('AC2 the dial link keeps digits and a leading plus only', () => {
    expect(telHref('+36 (1) 555-0100')).toBe('tel:+3615550100');
    expect(telHref(' 0612 345 678 ')).toBe('tel:0612345678');
    expect(mailHref(' joe@example.com ')).toBe('mailto:joe@example.com');
    // Nothing to dial or write to: no link.
    for (const bad of ['call me', '+', '  ', '']) expect(telHref(bad)).toBeNull();
    for (const bad of ['joe@', 'not an email', '']) expect(mailHref(bad)).toBeNull();
  });

  it('lists live contractors by name; the form shows empty strings for missing values', () => {
    expect(liveContractors([row('b'), row('a'), row('c', { deleted_at: 'x' })]).map((c) => c.id)).toEqual(['a', 'b']);
    expect(contractorFormOf(row('a'))).toEqual({ ...emptyContractorForm, name: 'a' });
  });

  it('AC4 offline: adding a contractor queues exactly one upsert, and editing queues a second for the same row', async () => {
    const db = await openHouseholdDb('h1');
    const ids = ['c1', 'm1', 'm2'];
    const deps = { uuid: () => ids.shift()!, now: () => '2026-12-11T10:00:00.000Z' };
    const id = await saveContractor(db, deps, { householdId: 'h1', form: { ...emptyContractorForm, name: 'Joe Plumber', trade: 'Plumbing', phone: '+36 1 555 0100' } });
    expect(id).toBe('c1');
    const queue = (await db.outbox.toArray()).map((r) => r.payload as { table: string; op: string; row_id: string; data: Record<string, unknown> });
    expect(queue).toHaveLength(1);
    expect(queue[0]).toMatchObject({ table: 'contractor', op: 'upsert', row_id: 'c1', data: { name: 'Joe Plumber', trade: 'Plumbing', phone: '+36 1 555 0100', email: null, notes: null } });
    await saveContractor(db, deps, { householdId: 'h1', id, form: { ...emptyContractorForm, name: 'Joe Plumber', email: 'joe@example.com' } });
    expect(await db.outbox.count()).toBe(2);
    expect((await db.contractor.get('c1'))?.email).toBe('joe@example.com');
    await db.close();
  });
});
