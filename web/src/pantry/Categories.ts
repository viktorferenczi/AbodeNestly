import type { Category } from '@abodenestly/contract';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

export type CategoryRowModel = { id: string; name: string; shelfDays: number | null; label: string };

/** The ten names `create_household` seeds (PANT-08-db). */
const DEFAULT_NAMES = ['Dairy', 'Meat', 'Fish', 'Fruit & veg', 'Bakery', 'Frozen', 'Dry goods', 'Tins & jars', 'Drinks', 'Other'];

export const MIN_SHELF_DAYS = 1;
export const MAX_SHELF_DAYS = 3650;

const byName = (a: { name: string }, b: { name: string }) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });

/** "7 days", "1 day", or "No shelf life" when there is none. */
export const shelfLabel = (days: number | null): string => (days == null ? 'No shelf life' : `${days} ${days === 1 ? 'day' : 'days'}`);

/** Live categories by name, ignoring case. */
export function categoryRows(categories: Category[]): CategoryRowModel[] {
  return categories
    .filter((c) => c.deleted_at == null)
    .sort(byName)
    .map((c) => ({ id: c.id, name: c.name, shelfDays: c.default_shelf_days, label: shelfLabel(c.default_shelf_days) }));
}

/** DESIGN D4 `defaults-only`: exactly the ten seeded names and nothing else, so the screen hints at adding one. */
export function isDefaultsOnly(categories: Category[]): boolean {
  const live = categories.filter((c) => c.deleted_at == null);
  return live.length === DEFAULT_NAMES.length && DEFAULT_NAMES.every((n) => live.some((c) => c.name === n));
}

/** `exceptId` is the category being edited, so keeping its own name is not a duplicate. */
export function validateCategoryName(name: string, categories: Category[], exceptId?: string): 'empty' | 'duplicate' | null {
  const key = name.trim().toLocaleLowerCase();
  if (!key) return 'empty';
  const clash = categories.some((c) => c.deleted_at == null && c.id !== exceptId && c.name.trim().toLocaleLowerCase() === key);
  return clash ? 'duplicate' : null;
}

/** Empty is "no shelf life" (null); otherwise whole days from 1 to 3650. */
export function parseShelfDays(text: string): number | null | 'invalid' {
  const t = text.trim();
  if (t === '') return null;
  if (!/^\d+$/.test(t)) return 'invalid';
  const n = Number(t);
  return n >= MIN_SHELF_DAYS && n <= MAX_SHELF_DAYS ? n : 'invalid';
}

/** The added date (`YYYY-MM-DD`) plus `shelfDays` calendar days; null shelf life, or a bad date, means no suggestion. UTC math, so DST never shifts the day. */
export function suggestExpiry(addedAt: string, shelfDays: number | null): string | null {
  if (shelfDays == null) return null;
  const start = Date.parse(`${addedAt}T00:00:00Z`);
  if (Number.isNaN(start)) return null;
  return new Date(start + shelfDays * 86_400_000).toISOString().slice(0, 10);
}

export async function createCategory(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; name: string; shelfDays: number | null },
): Promise<string> {
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  // The server owns updated_at and sync_seq; the local row carries placeholders until the next pull replaces it.
  const row: Category = {
    id,
    household_id: input.householdId,
    name: input.name.trim(),
    default_shelf_days: input.shelfDays,
    deleted_at: null,
    created_at: now,
    updated_at: now,
    sync_seq: 0,
  };
  await mutate(db, deps).upsert('category', row);
  return id;
}

/** Writes only the changed columns; an unchanged save writes nothing and returns false. */
export async function updateCategory(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  before: Category,
  fields: { name: string; shelfDays: number | null },
): Promise<boolean> {
  const changed: Record<string, unknown> = {};
  if (fields.name.trim() !== before.name) changed.name = fields.name.trim();
  if (fields.shelfDays !== before.default_shelf_days) changed.default_shelf_days = fields.shelfDays;
  if (Object.keys(changed).length === 0) return false;
  await mutate(db, deps).patch('category', before.id, changed);
  return true;
}

/** Soft delete. Items keep their `category_id`; D2 shows a deleted category as "(deleted)". */
export const deleteCategory = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string) => mutate(db, deps).remove('category', id);
