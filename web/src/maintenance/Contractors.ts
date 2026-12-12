import type { Contractor } from '@abodenestly/contract';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

export type ContractorForm = { name: string; trade: string; phone: string; email: string; notes: string };

export const emptyContractorForm: ContractorForm = { name: '', trade: '', phone: '', email: '', notes: '' };

export const contractorFormOf = (c: Contractor): ContractorForm => ({
  name: c.name,
  trade: c.trade ?? '',
  phone: c.phone ?? '',
  email: c.email ?? '',
  notes: c.notes ?? '',
});

/** Live contractors by name. */
export const liveContractors = (rows: Contractor[]): Contractor[] =>
  rows.filter((c) => c.deleted_at == null).sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }) || a.id.localeCompare(b.id));

/** A loose shape check, not a deliverability test: one `@`, text either side, a dot in the domain. */
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/** SPEC §8 / MAINT-09-db: the name is required. An email, when given, has to look like one. */
export function validateContractor(f: ContractorForm): { name?: 'empty'; email?: 'email' } {
  const out: { name?: 'empty'; email?: 'email' } = {};
  if (!f.name.trim()) out.name = 'empty';
  if (f.email.trim() && !EMAIL.test(f.email.trim())) out.email = 'email';
  return out;
}

/** `tel:` target: digits and a leading plus only, so "+36 (1) 555-0100" cannot break the link. Null when no digit is left, so no dead link is shown. */
export function telHref(phone: string): string | null {
  const dialable = phone.trim().replace(/(?!^\+)[^\d]/g, '');
  return /\d/.test(dialable) ? `tel:${dialable}` : null;
}

/** `mailto:` target, or null when the text does not look like an email (the same check the form applies). */
export const mailHref = (email: string): string | null => (EMAIL.test(email.trim()) ? `mailto:${email.trim()}` : null);

const orNull = (s: string) => (s.trim() === '' ? null : s.trim());

/** The server owns updated_at and sync_seq; the local row carries placeholders until the next pull replaces it. */
export async function saveContractor(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; id?: string; form: ContractorForm },
): Promise<string> {
  const f = input.form;
  const fields = { name: f.name.trim(), trade: orNull(f.trade), phone: orNull(f.phone), email: orNull(f.email), notes: orNull(f.notes) };
  if (input.id) {
    await mutate(db, deps).patch('contractor', input.id, fields);
    return input.id;
  }
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  const row: Contractor = { id, household_id: input.householdId, ...fields, deleted_at: null, created_at: now, updated_at: now, sync_seq: 0 };
  await mutate(db, deps).upsert('contractor', row);
  return id;
}
