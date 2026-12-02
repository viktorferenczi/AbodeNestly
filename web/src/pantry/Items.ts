import type { PantryItem } from '@abodenestly/contract';
import { formatExpiry } from '../core/InviteSheet.ts';
import { nameKey } from '../lib/nameKey.ts';
import { quantityText, round3 } from '../lib/quantity.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';
import { itemsIn, locationRows } from './Locations.ts';
import type { Location } from '@abodenestly/contract';

/** What the sheet edits, as typed. Dates are `YYYY-MM-DD` or empty. */
export type ItemForm = {
  name: string;
  unit: string;
  locationId: string;
  categoryId: string;
  addedAt: string;
  expiresAt: string;
  note: string;
  /** The stepper's text; empty means no threshold (never auto-add). */
  lowThreshold: string;
  autoAdd: boolean;
};
/** What gets stored: trimmed, blanks as null. Quantity is not here: only movements change it (SPEC §5). */
export type ItemFields = {
  name: string;
  unit: string | null;
  location_id: string | null;
  category_id: string | null;
  added_at: string;
  expires_at: string | null;
  note: string | null;
  low_threshold: number | null;
  auto_add: boolean;
};

export type ItemGroup = { id: string | null; name: string; items: PantryItem[] };

/** DESIGN A6: how long a delete can be undone. */
export const UNDO_MS = 5000;

/** DESIGN D1: warn at 7 days or fewer. */
export const SOON_DAYS = 7;

/** Local calendar date as `YYYY-MM-DD`. */
export function todayISO(now: Date = new Date()): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${now.getFullYear()}-${p(now.getMonth() + 1)}-${p(now.getDate())}`;
}

const dayNumber = (iso: string) => Date.parse(`${iso}T00:00:00Z`) / 86_400_000;

/** `soon`: today up to 7 days ahead; `expired`: before today. */
export function expiryState(expiresAt: string | null, today: string): 'expired' | 'soon' | null {
  if (!expiresAt) return null;
  const days = dayNumber(expiresAt) - dayNumber(today);
  if (days < 0) return 'expired';
  return days <= SOON_DAYS ? 'soon' : null;
}

/** "Expires 3 Dec", "Expires 3 Dec · soon" or "Expired 1 Dec"; null with no date. A date-only value is read as UTC so no zone shifts the day. */
export function expiryCaption(expiresAt: string | null, today: string, locale?: string): string | null {
  if (!expiresAt) return null;
  const day = formatExpiry(expiresAt, locale, 'UTC');
  const state = expiryState(expiresAt, today);
  if (state === 'expired') return `Expired ${day}`;
  return state === 'soon' ? `Expires ${day} · soon` : `Expires ${day}`;
}

/** "2 kg", "1". Read-only on D2 until the stepper (PANT-03). */
export function quantityLabel(quantity: number, unit: string | null): string {
  const n = new Intl.NumberFormat(undefined, { maximumFractionDigits: 3 }).format(quantity);
  return unit ? `${n} ${unit}` : n;
}

/**
 * Live items by location in the D1 order, each group sorted by name. `selected` null is All (a heading per group,
 * empty groups left out); otherwise just that place. Items with no live location land in a trailing "No location" group.
 */
export function itemRows(items: PantryItem[], locations: Location[], selected: string | null): ItemGroup[] {
  const places = locationRows(locations, []);
  const known = new Set(places.map((l) => l.id));
  const byName = (a: PantryItem, b: PantryItem) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
  const live = itemsIn(items, selected);
  const groups: ItemGroup[] = places
    .filter((l) => selected === null || l.id === selected)
    .map((l) => ({ id: l.id, name: l.name, items: live.filter((i) => i.location_id === l.id).sort(byName) }));
  if (selected === null) {
    const orphans = live.filter((i) => !i.location_id || !known.has(i.location_id)).sort(byName);
    groups.push({ id: null, name: 'No location', items: orphans });
  }
  return selected === null ? groups.filter((g) => g.items.length > 0) : groups;
}

export const validateItem = (name: string): 'empty' | null => (name.trim() ? null : 'empty');

export type ThresholdParse = { ok: true; value: number | null } | { ok: false };

/** Blank is "no threshold". Otherwise a number from 0 with at most 3 decimals; a comma works as the decimal mark. 0 is valid: "low when out". */
export function parseThreshold(text: string): ThresholdParse {
  const t = text.trim();
  if (t === '') return { ok: true, value: null };
  if (!/^\d+([.,]\d{1,3})?$/.test(t)) return { ok: false };
  return { ok: true, value: Number(t.replace(',', '.')) };
}

/** DESIGN D2 `low`: the stored quantity is at or under the threshold. A null threshold is never low. */
export const isLow = (item: Pick<PantryItem, 'quantity' | 'low_threshold'>): boolean =>
  item.low_threshold !== null && item.quantity <= item.low_threshold;

export function formFrom(item: PantryItem | null, defaults: { locationId: string; today: string }): ItemForm {
  return {
    name: item?.name ?? '',
    unit: item?.unit ?? '',
    locationId: item ? (item.location_id ?? '') : defaults.locationId,
    categoryId: item?.category_id ?? '',
    addedAt: item?.added_at ?? defaults.today,
    expiresAt: item?.expires_at ?? '',
    note: item?.note ?? '',
    lowThreshold: quantityText(item?.low_threshold ?? null),
    autoAdd: item?.auto_add ?? true,
  };
}

/** Null when the form cannot be saved (blank name, bad threshold). A blank added date means today. */
export function toFields(form: ItemForm, today: string): ItemFields | null {
  const name = form.name.trim();
  const threshold = parseThreshold(form.lowThreshold);
  if (!name || !threshold.ok) return null;
  return {
    name,
    unit: form.unit.trim() || null,
    location_id: form.locationId || null,
    category_id: form.categoryId || null,
    added_at: form.addedAt || today,
    expires_at: form.expiresAt || null,
    note: form.note.trim() || null,
    low_threshold: threshold.value,
    auto_add: form.autoAdd,
  };
}

export async function createItem(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; fields: ItemFields; /** Only for a product the lookup found (foreign key to product). */ barcode?: string },
): Promise<string> {
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  // The server owns updated_at, sync_seq and quantity. The local row shows its default quantity (1) until the next pull
  // replaces it; `quantity` never travels (sendableFields drops it for pantry_item).
  const row: PantryItem = {
    id,
    household_id: input.householdId,
    ...input.fields,
    name_key: nameKey(input.fields.name),
    quantity: 1,
    barcode: input.barcode ?? null,
    deleted_at: null,
    created_at: now,
    updated_at: now,
    sync_seq: 0,
  };
  await mutate(db, deps).upsert('pantry_item', row);
  return id;
}

/** Writes only the changed columns; an unchanged save writes nothing and returns false. */
export async function updateItem(db: HouseholdDb, deps: Partial<MutateDeps>, before: PantryItem, fields: ItemFields): Promise<boolean> {
  const changed: Record<string, unknown> = {};
  for (const key of ['name', 'unit', 'location_id', 'category_id', 'added_at', 'expires_at', 'note', 'low_threshold', 'auto_add'] as const) {
    if (fields[key] !== before[key]) changed[key] = fields[key];
  }
  if (Object.keys(changed).length === 0) return false;
  // name_key is server-owned (never pushed); locally it keeps search matching until the next pull.
  await mutate(db, deps).patch('pantry_item', before.id, changed, 'name' in changed ? { name_key: nameKey(fields.name) } : {});
  return true;
}

/**
 * Runs `fn` in one 'rw' transaction over pantry_item and outbox, so a read and the write it decides are atomic.
 * mutate()'s own commit transaction (same tables, 'rw') nests inside. Its onQueued is held back until the outer
 * transaction has committed, so the sync kick never sees an uncommitted outbox.
 */
async function atomically<T>(db: HouseholdDb, deps: Partial<MutateDeps>, fn: (inner: Partial<MutateDeps>) => Promise<T>): Promise<T> {
  let queued = false;
  const result = await db.transaction('rw', db.pantry_item, db.outbox, () => fn({ ...deps, onQueued: () => void (queued = true) }));
  if (queued) deps.onQueued?.();
  return result;
}

/**
 * Minus on a row (DESIGN D1): one unit as `used`, but never more than is left, so 0.5 goes to 0 and not below.
 * The read and the write share one transaction, so two quick taps cannot both spend the last unit.
 * Returns false (and writes nothing) at 0 or less.
 */
export function consumeOne(db: HouseholdDb, deps: Partial<MutateDeps>, id: string): Promise<boolean> {
  return atomically(db, deps, async (inner) => {
    const q = (await db.pantry_item.get(id))?.quantity ?? 0;
    if (q <= 0) return false;
    await mutate(db, inner).delta(id, -round3(Math.min(1, q)), 'used');
    return true;
  });
}

/** Plus on a row: one unit as `added`. */
export const addOne = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string) => mutate(db, deps).delta(id, 1, 'added');

/**
 * Finishes an item (DESIGN D1 delete, D3 Used/Discard): what is left is a movement of `reason` first (none when nothing is),
 * then the soft delete, in one transaction.
 */
export function finishItem(db: HouseholdDb, deps: Partial<MutateDeps>, id: string, reason: 'used' | 'discarded'): Promise<void> {
  return atomically(db, deps, async (inner) => {
    const q = (await db.pantry_item.get(id))?.quantity ?? 0;
    await mutate(db, inner).removeWithDelta(id, q > 0 ? -round3(q) : 0, reason);
  });
}

/** Delete: what is left is `discarded` first, then the soft delete. */
export const deleteItem = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string) => finishItem(db, deps, id, 'discarded');

/**
 * PANT-09: a row from the barcode scanner (DESIGN C7): the name, in this place, added today, everything else empty.
 * `barcode` is set only for a product the lookup found (foreign key to product).
 */
export function addScanned(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; locationId: string | null },
  row: { name: string; barcode?: string },
): Promise<string> {
  const fields: ItemFields = {
    name: row.name,
    unit: null,
    location_id: input.locationId,
    category_id: null,
    added_at: todayISO(),
    expires_at: null,
    note: null,
    low_threshold: null,
    auto_add: true,
  };
  return createItem(db, deps, { householdId: input.householdId, fields, barcode: row.barcode });
}
