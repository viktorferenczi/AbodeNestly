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
export function sortByAisle<T extends { name: string; created_at: string; manual_position?: number | null | undefined }>(items: readonly T[], orders: readonly OrderRow[], storeId: string | null): T[] {
  const byCreated = (a: T, b: T) => a.created_at.localeCompare(b.created_at);
  // SHOP-07: dragged rows come first by manual_position, then the learned order (same as api/_lib/shares.ts).
  const manual = (a: T, b: T) => {
    const ma = a.manual_position ?? null;
    const mb = b.manual_position ?? null;
    if (ma === null && mb === null) return 0;
    if (ma === null) return 1;
    if (mb === null) return -1;
    return ma - mb;
  };
  if (!storeId) return [...items].sort((a, b) => manual(a, b) || byCreated(a, b));
  const position = new Map<string, number>();
  for (const o of orders) if (o.store_id === storeId && typeof o.mean_position === 'number') position.set(o.name_key, o.mean_position);
  return [...items].sort((a, b) => {
    const m = manual(a, b);
    if (m) return m;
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
 * The writes that make the row at `from` land at `to` (AC4). Positions are means, not ranks, so setting the row to its
 * index is not enough: with ties or gaps (`0,1,2` or `10,20,30`) it can stay where it was. The row takes the midpoint
 * of its new neighbours (one write); when the neighbours leave no room (a tie) every row whose position is not its
 * index is renumbered.
 */
export function planMove(rows: readonly AisleRowModel[], from: number, to: number): { nameKey: string; position: number }[] {
  const moved = rows[from];
  if (!moved) return [];
  const order = rows.filter((_, i) => i !== from);
  order.splice(to, 0, moved);
  const prev = order[to - 1]?.meanPosition;
  const next = order[to + 1]?.meanPosition;
  const position = prev !== undefined && next !== undefined ? (prev + next) / 2 : prev !== undefined ? prev + 1 : next !== undefined ? next - 1 : 0;
  if ((prev === undefined || position > prev) && (next === undefined || position < next)) return [{ nameKey: moved.nameKey, position }];
  return order.flatMap((r, i) => (r.meanPosition === i ? [] : [{ nameKey: r.nameKey, position: i }]));
}

/**
 * C5 drag (AC4): writes the plan of the move, each row with samples 5. `store_item_order` has no id, so /sync cannot
 * carry it: this writes straight to the server (SPEC §7) and, once a write succeeds, to the local table so the screen
 * updates at once. A failure (offline) stops there and writes nothing more.
 */
export async function placeItem(db: HouseholdDb, client: OrderWriter, input: { householdId: string; storeId: string; rows: readonly AisleRowModel[]; from: number; to: number }): Promise<Result<void>> {
  for (const w of planMove(input.rows, input.from, input.to)) {
    const row = { household_id: input.householdId, store_id: input.storeId, name_key: w.nameKey, mean_position: w.position, samples: DRAG_SAMPLES };
    const res = await client.upsertStoreItemOrder(row);
    if (!res.ok) return res;
    await db.store_item_order.put(row);
  }
  return { ok: true, value: undefined };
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
