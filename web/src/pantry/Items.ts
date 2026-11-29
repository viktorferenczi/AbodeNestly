import type { PantryItem } from '@abodenestly/contract';
import { formatExpiry } from '../core/InviteSheet.ts';
import { nameKey } from '../lib/nameKey.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';
import { itemsIn, locationRows } from './Locations.ts';
import type { Location } from '@abodenestly/contract';

/** What the sheet edits, as typed. Dates are `YYYY-MM-DD` or empty. */
export type ItemForm = { name: string; unit: string; locationId: string; addedAt: string; expiresAt: string; note: string };
/** What gets stored: trimmed, blanks as null. Quantity is not here: only movements change it (SPEC §5). */
export type ItemFields = {
  name: string;
  unit: string | null;
  location_id: string | null;
  added_at: string;
  expires_at: string | null;
  note: string | null;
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

export function formFrom(item: PantryItem | null, defaults: { locationId: string; today: string }): ItemForm {
  return {
    name: item?.name ?? '',
    unit: item?.unit ?? '',
    locationId: item ? (item.location_id ?? '') : defaults.locationId,
    addedAt: item?.added_at ?? defaults.today,
    expiresAt: item?.expires_at ?? '',
    note: item?.note ?? '',
  };
}

/** Null when the form cannot be saved (blank name). A blank added date means today. */
export function toFields(form: ItemForm, today: string): ItemFields | null {
  const name = form.name.trim();
  if (!name) return null;
  return {
    name,
    unit: form.unit.trim() || null,
    location_id: form.locationId || null,
    added_at: form.addedAt || today,
    expires_at: form.expiresAt || null,
    note: form.note.trim() || null,
  };
}

export async function createItem(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; fields: ItemFields },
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
    category_id: null,
    quantity: 1,
    low_threshold: null,
    auto_add: false,
    barcode: null,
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
  for (const key of ['name', 'unit', 'location_id', 'added_at', 'expires_at', 'note'] as const) {
    if (fields[key] !== before[key]) changed[key] = fields[key];
  }
  if (Object.keys(changed).length === 0) return false;
  // name_key is server-owned (never pushed); locally it keeps search matching until the next pull.
  await mutate(db, deps).patch('pantry_item', before.id, changed, 'name' in changed ? { name_key: nameKey(fields.name) } : {});
  return true;
}

// TODO(X5/PANT-03): enqueue the `discarded` movement here, in the same transaction, once pantry_movement is a server table.
export const deleteItem = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string) => mutate(db, deps).remove('pantry_item', id);
