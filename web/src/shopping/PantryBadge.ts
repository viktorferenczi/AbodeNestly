import type { ListItem } from '@abodenestly/contract';

export const PANTRY_BADGE = 'from pantry';

type Modules = { pantry: boolean };

/** SHOP-16 AC1/AC4: the badge reads the local row only, so it works offline; with pantry off it never shows. */
export const pantryBadge = (item: Pick<ListItem, 'source'>, modules: Modules): string | undefined =>
  modules.pantry && item.source === 'pantry' ? PANTRY_BADGE : undefined;

/** SHOP-16 AC2/AC4: checking off a pantry-sourced item asks "Restock pantry?" only while pantry is on. */
export const offersRestock = (item: Pick<ListItem, 'source'>, modules: Modules): boolean => pantryBadge(item, modules) != null;

/**
 * Yes hands the item to `onRestock` (X2 writes the `pantry_movement`); No does nothing: this module never writes a pantry movement (AC3).
 * The check-off itself is not affected by the answer.
 */
export function answerRestock(answer: 'yes' | 'no', item: ListItem, onRestock: (item: ListItem) => void): void {
  if (answer === 'yes') onRestock(item);
}
