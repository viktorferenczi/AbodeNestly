import type { Location, LocationKind } from '@abodenestly/contract';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

export type LocationRowModel = { id: string; name: string; kind: LocationKind; count: number };

/** The kinds CORE-02-db seeds, in the order DESIGN D1 shows them. `other` is only ever a person's own place. */
const KIND_ORDER: LocationKind[] = ['fridge', 'freezer', 'pantry', 'other'];
const SEEDED: LocationKind[] = ['fridge', 'freezer', 'pantry'];

export const KIND_LABEL: Record<LocationKind, string> = { fridge: 'Fridge', freezer: 'Freezer', pantry: 'Pantry', other: 'Other' };

type ItemRef = { location_id?: string | null; deleted_at?: string | null };

/** Live locations (defaults first in kind order, then by name) with the number of live items kept in each. */
export function locationRows(locations: Location[], items: ItemRef[]): LocationRowModel[] {
  const counts = new Map<string, number>();
  for (const i of items) {
    if (i.deleted_at != null || !i.location_id) continue;
    counts.set(i.location_id, (counts.get(i.location_id) ?? 0) + 1);
  }
  return locations
    .filter((l) => l.deleted_at == null)
    .sort(
      (a, b) =>
        KIND_ORDER.indexOf(a.kind) - KIND_ORDER.indexOf(b.kind) || a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }),
    )
    .map((l) => ({ id: l.id, name: l.name, kind: l.kind, count: counts.get(l.id) ?? 0 }));
}

/** DESIGN D4 `defaults-only`: nothing but the seeded places, so the screen hints at adding one. */
export function isDefaultsOnly(locations: Location[]): boolean {
  const live = locations.filter((l) => l.deleted_at == null);
  return live.length <= SEEDED.length && live.every((l) => SEEDED.includes(l.kind));
}

/** "N items", only when there is something in the place. */
export const countLabel = (n: number): string | null => (n <= 0 ? null : `${n} ${n === 1 ? 'item' : 'items'}`);

/** `exceptId` is the location being renamed, so keeping its own name is not a duplicate. */
export function validateLocationName(name: string, locations: Location[], exceptId?: string): 'empty' | 'duplicate' | null {
  const key = name.trim().toLocaleLowerCase();
  if (!key) return 'empty';
  const clash = locations.some((l) => l.deleted_at == null && l.id !== exceptId && l.name.trim().toLocaleLowerCase() === key);
  return clash ? 'duplicate' : null;
}

/** D1's segmented control: `null` is "All". PANT-02 renders the result. */
export function itemsIn<T extends ItemRef>(items: T[], locationId: string | null): T[] {
  return items.filter((i) => i.deleted_at == null && (locationId === null || i.location_id === locationId));
}

export async function createLocation(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; name: string; kind?: LocationKind },
): Promise<string> {
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  // The server owns updated_at and sync_seq; the local row carries placeholders until the next pull replaces it.
  const row: Location = {
    id,
    household_id: input.householdId,
    name: input.name.trim(),
    kind: input.kind ?? 'other',
    deleted_at: null,
    created_at: now,
    updated_at: now,
    sync_seq: 0,
  };
  await mutate(db, deps).upsert('location', row);
  return id;
}

// Only name travels, so a change of another column made on another device is not overwritten.
export const renameLocation = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string, name: string) =>
  mutate(db, deps).patch('location', id, { name: name.trim() });
