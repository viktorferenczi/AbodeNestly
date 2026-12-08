import type { StoreItemOrder } from '@abodenestly/contract';
import type { AuthClient, Result } from '../core/auth/authClient.ts';
import { nameKey } from '../lib/nameKey.ts';
import type { HouseholdDb } from '../sync/db.ts';

/** DESIGN C5: a drag sets the position directly and counts as this many samples, so check-offs move it slowly after. */
export const DRAG_SAMPLES = 5;

type OrderRow = Pick<StoreItemOrder, 'store_id' | 'name_key'> & { mean_position?: number | undefined };

/**
 * SHOP-06: the list in the order the household walks the store (AC1). An item with no order row for that store goes
 * after every learned one (AC2), and a list without a store keeps insertion order, oldest first (AC3). Equal
 * positions and unseen items keep oldest first, so the order is the same on every device.
 */
export function sortByAisle<T extends { name: string; created_at: string }>(items: readonly T[], orders: readonly OrderRow[], storeId: string | null): T[] {
  const byCreated = (a: T, b: T) => a.created_at.localeCompare(b.created_at);
  if (!storeId) return [...items].sort(byCreated);
  const position = new Map<string, number>();
  for (const o of orders) if (o.store_id === storeId && typeof o.mean_position === 'number') position.set(o.name_key, o.mean_position);
  return [...items].sort((a, b) => {
    const pa = position.get(nameKey(a.name));
    const pb = position.get(nameKey(b.name));
    if (pa === undefined && pb === undefined) return byCreated(a, b);
    if (pa === undefined) return 1;
    if (pb === undefined) return -1;
    return pa - pb || byCreated(a, b);
  });
}

export type AisleRowModel = { nameKey: string; name: string; meanPosition: number; samples: number };

/**
 * The learned rows of one store for C5, first stop first. `names` maps a name_key to the name the household typed
 * (from its list items), so the screen does not show a lower-cased key when a real name is known.
 */
export function aisleRows(orders: readonly (OrderRow & { samples?: number | undefined })[], storeId: string, names: ReadonlyMap<string, string>): AisleRowModel[] {
  return orders
    .filter((o) => o.store_id === storeId && typeof o.mean_position === 'number')
    .map((o) => ({ nameKey: o.name_key, name: names.get(o.name_key) ?? o.name_key, meanPosition: o.mean_position as number, samples: o.samples ?? 1 }))
    .sort((a, b) => a.meanPosition - b.meanPosition || a.nameKey.localeCompare(b.nameKey));
}

/** The most recent spelling of each name_key among the household's items, by creation time. */
export function nameLookup(items: readonly { name: string; created_at: string }[]): Map<string, string> {
  const out = new Map<string, { name: string; at: string }>();
  for (const i of items) {
    const key = nameKey(i.name);
    const seen = out.get(key);
    if (!seen || i.created_at > seen.at) out.set(key, { name: i.name, at: i.created_at });
  }
  return new Map([...out].map(([k, v]) => [k, v.name]));
}

export type OrderWriter = Pick<AuthClient, 'upsertStoreItemOrder' | 'deleteStoreItemOrders'>;

/**
 * C5 drag (AC4): the dropped row's mean_position becomes its new index and its samples 5. `store_item_order` has no id,
 * so /sync cannot carry it: this writes straight to the server (SPEC §7) and, once that succeeds, to the local table so
 * the screen updates at once. A failure (offline) writes nothing locally.
 */
export async function placeItem(db: HouseholdDb, client: OrderWriter, input: { householdId: string; storeId: string; nameKey: string; index: number }): Promise<Result<void>> {
  const row = { household_id: input.householdId, store_id: input.storeId, name_key: input.nameKey, mean_position: input.index, samples: DRAG_SAMPLES };
  const res = await client.upsertStoreItemOrder(row);
  if (res.ok) await db.store_item_order.put(row);
  return res;
}

/** C5 "Reset learning" (AC5): deletes every order row of the store, on the server first and then locally. */
export async function resetLearning(db: HouseholdDb, client: OrderWriter, storeId: string): Promise<Result<void>> {
  const res = await client.deleteStoreItemOrders(storeId);
  if (res.ok) {
    const keys = await db.store_item_order.filter((o) => o.store_id === storeId).primaryKeys();
    await db.store_item_order.bulkDelete(keys);
  }
  return res;
}

/** Moves the row at `from` to index `to` in a list of `length` rows, or `null` when that is no move. */
export const moveTarget = (from: number, to: number, length: number): number | null =>
  from === to || from < 0 || to < 0 || from >= length || to >= length ? null : to;
