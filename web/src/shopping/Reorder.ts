import type { ListItem, Mutation } from '@abodenestly/contract';
import type { AuthClient } from '../core/auth/authClient.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { sendableFields, type MutateDeps } from '../sync/outbox.ts';
import { DRAG_SAMPLES, moveTarget } from './AisleOrder.ts';

/**
 * SHOP-07 AC2: the new `manual_position` of each row once `from` is dropped at `to`. Every row of the list takes its
 * index, so the order stays fully manual after a drag; only rows whose value changes are returned (fewer writes).
 */
export function reorderPlan(items: readonly Pick<ListItem, 'id' | 'manual_position'>[], from: number, to: number): { id: string; position: number }[] {
  const target = moveTarget(from, to, items.length);
  const moved = items[from];
  if (target === null || !moved) return [];
  const order = items.filter((_, i) => i !== from);
  order.splice(target, 0, moved);
  return order.flatMap((r, i) => (r.manual_position === i ? [] : [{ id: r.id, position: i }]));
}

type MoveInput = { householdId: string; storeId: string | null; items: readonly ListItem[]; from: number; to: number };

/**
 * A drag drop (AC2-AC4): the `manual_position` changes (local row plus one outbox upsert each) and, when the list has a
 * store, the teach of the store order commit in one local transaction, so offline neither is lost. The teach cannot go
 * through /sync (`store_item_order` has no id), so it waits in `order_queue` for `drainOrders`.
 */
export async function moveItem(db: HouseholdDb, deps: Partial<MutateDeps>, input: MoveInput): Promise<void> {
  const plan = reorderPlan(input.items, input.from, input.to);
  const moved = input.items[input.from];
  if (!moved || plan.length === 0) return;
  const now = deps.now ?? (() => new Date().toISOString());
  const uuid = deps.uuid ?? (() => crypto.randomUUID());
  const target = moveTarget(input.from, input.to, input.items.length) ?? input.to;
  await db.transaction('rw', db.list_item, db.outbox, db.order_queue, db.store_item_order, async () => {
    for (const p of plan) {
      const data = sendableFields('list_item', { manual_position: p.position });
      const payload: Mutation = { id: uuid(), table: 'list_item', op: 'upsert', row_id: p.id, data, client_ts: now() };
      await db.list_item.update(p.id, { manual_position: p.position });
      await db.outbox.add({ table: 'list_item', op: 'upsert', payload });
    }
    if (input.storeId) {
      // Teach rule of C5: the drop index as the position, counting as DRAG_SAMPLES check-offs.
      const row = { household_id: input.householdId, store_id: input.storeId, name_key: moved.name_key, mean_position: target, samples: DRAG_SAMPLES };
      await db.order_queue.put(row);
      await db.store_item_order.put(row);
    }
  });
  deps.onQueued?.();
}

/**
 * Writes the queued teaches to the server, oldest first, stopping at the first failure (offline) so the rest stay for
 * the next attempt. A row that was replaced by a newer drag while its write was in flight stays queued.
 */
export async function drainOrders(db: HouseholdDb, client: Pick<AuthClient, 'upsertStoreItemOrder'>, householdId: string): Promise<void> {
  const rows = await db.order_queue.where('household_id').equals(householdId).toArray();
  for (const row of rows) {
    const res = await client.upsertStoreItemOrder(row);
    if (!res.ok) return;
    const current = await db.order_queue.get([row.store_id, row.name_key]);
    if (current && current.mean_position === row.mean_position) await db.order_queue.delete([row.store_id, row.name_key]);
  }
}
