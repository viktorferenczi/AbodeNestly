import type { PantryItem } from '@abodenestly/contract';

export type EatSoonGroup = { key: 'today' | 'tomorrow' | 'week'; title: string; items: PantryItem[] };

const dayNumber = (iso: string) => Date.parse(`${iso}T00:00:00Z`) / 86_400_000;

/**
 * DESIGN D3: live items expiring on or before today + 7 days, grouped Today (including already expired), Tomorrow and
 * This week (today + 2 to today + 7), each sorted by expiry and then by name ignoring case. Items with no expiry are
 * never listed; empty groups are left out.
 */
export function eatSoonGroups(items: PantryItem[], today: string): EatSoonGroup[] {
  const byExpiryThenName = (a: PantryItem, b: PantryItem) =>
    a.expires_at!.localeCompare(b.expires_at!) || a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
  const live = items.filter((i) => i.deleted_at == null && i.expires_at).sort(byExpiryThenName);
  const days = (i: PantryItem) => dayNumber(i.expires_at!) - dayNumber(today);
  const groups: EatSoonGroup[] = [
    { key: 'today', title: 'Today', items: live.filter((i) => days(i) <= 0) },
    { key: 'tomorrow', title: 'Tomorrow', items: live.filter((i) => days(i) === 1) },
    { key: 'week', title: 'This week', items: live.filter((i) => days(i) >= 2 && days(i) <= 7) },
  ];
  return groups.filter((g) => g.items.length > 0);
}
