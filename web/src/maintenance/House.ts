import type { House } from '@abodenestly/contract';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

export type HouseForm = { name: string; address: string; buildYear: string; notes: string };

export const emptyForm: HouseForm = { name: '', address: '', buildYear: '', notes: '' };

export const formOf = (h: House): HouseForm => ({
  name: h.name,
  address: h.address ?? '',
  buildYear: h.build_year == null ? '' : String(h.build_year),
  notes: h.notes ?? '',
});

/** Live houses, oldest first, so a new one lands at the end of the list. */
export const liveHouses = (rows: House[]): House[] =>
  rows.filter((h) => h.deleted_at == null).sort((a, b) => (a.created_at ?? '').localeCompare(b.created_at ?? '') || a.id.localeCompare(b.id));

/** SPEC §8 / MAINT-01-db: the name is required; a build year, when given, is four digits (1000 to 9999). */
export function validateHouse(f: HouseForm): { name?: 'empty'; buildYear?: 'year' } {
  const out: { name?: 'empty'; buildYear?: 'year' } = {};
  if (!f.name.trim()) out.name = 'empty';
  const year = f.buildYear.trim();
  if (year && !(/^\d{4}$/.test(year) && Number(year) >= 1000)) out.buildYear = 'year';
  return out;
}

const orNull = (s: string) => (s.trim() === '' ? null : s.trim());

/** The server owns updated_at and sync_seq; the local row carries placeholders until the next pull replaces it. */
export async function saveHouse(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; id?: string; form: HouseForm },
): Promise<string> {
  const f = input.form;
  const fields = { name: f.name.trim(), address: orNull(f.address), build_year: f.buildYear.trim() ? Number(f.buildYear.trim()) : null, notes: orNull(f.notes) };
  if (input.id) {
    await mutate(db, deps).patch('house', input.id, fields);
    return input.id;
  }
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  const row: House = { id, household_id: input.householdId, ...fields, deleted_at: null, created_at: now, updated_at: now, sync_seq: 0 };
  await mutate(db, deps).upsert('house', row);
  return id;
}
