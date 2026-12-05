import type { ListItem } from '@abodenestly/contract';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

/** PANT-15 AC1/AC2: the bought amount is the list quantity, or 1 when it has none. */
export const restockDelta = (item: Pick<ListItem, 'quantity'>): number => (item.quantity != null && item.quantity > 0 ? item.quantity : 1);

/**
 * PANT-15: Yes on "Restock pantry?" (SHOP-16). Queues one `restocked` movement against the pantry item the list line came from, and the
 * local quantity includes it at once (AC4). Returns false when the line has no live pantry item to restock, and then writes nothing.
 * No is not a call to this function (AC3). X5 applies the movement on the server.
 */
export async function restockFromListItem(db: HouseholdDb, deps: Partial<MutateDeps>, item: Pick<ListItem, 'quantity' | 'pantry_item_id'>): Promise<boolean> {
  if (!item.pantry_item_id) return false;
  const target = await db.pantry_item.get(item.pantry_item_id);
  if (!target || target.deleted_at != null) return false;
  await mutate(db, deps).delta(target.id, restockDelta(item), 'restocked');
  return true;
}
