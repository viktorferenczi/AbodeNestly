import type { PantryItem } from '@abodenestly/contract';

/** Case- and accent-insensitive form of a search text or an item name. */
export function foldText(text: string): string {
  return text
    .normalize('NFD')
    .replace(/\p{M}/gu, '')
    .toLocaleLowerCase();
}

/** DESIGN D1 SearchField: items whose name contains the trimmed query. An empty query keeps everything. */
export function filterItems(items: PantryItem[], query: string): PantryItem[] {
  const q = foldText(query.trim());
  if (!q) return items;
  return items.filter((i) => foldText(i.name).includes(q));
}
