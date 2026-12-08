import type { ListItem } from '@abodenestly/contract';

/**
 * SHOP-17 AC1: a line sent from a maintenance task says which job it is for, "for: Boiler service". The title comes from the
 * local `maint_task` row, so a rename shows after the next pull (AC2) and the badge renders offline (AC4). A manual line has no
 * badge (AC3). It does not look at the module switches: a maintenance-sourced row is a shopping row and keeps its badge when
 * maintenance is later switched off (AC5). A task the device has no row for (not pulled yet) shows no badge rather than a guess.
 */
export const taskBadge = (item: Pick<ListItem, 'source' | 'maint_task_id'>, titles: ReadonlyMap<string, string>): string | undefined => {
  if (item.source !== 'maintenance' || !item.maint_task_id) return undefined;
  const title = titles.get(item.maint_task_id);
  return title ? `for: ${title}` : undefined;
};
