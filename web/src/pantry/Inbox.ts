import type { Notification } from '@abodenestly/contract';
import type { HouseholdDb, OutboxRow } from '../sync/db.ts';
import type { Modules } from '../core/household/HouseholdProvider.tsx';

/** DESIGN B10: newest first; the id breaks a tie so the order is stable. */
export function inboxRows(rows: readonly Notification[]): Notification[] {
  return [...rows].sort((a, b) => (a.created_at < b.created_at ? 1 : a.created_at > b.created_at ? -1 : a.id < b.id ? -1 : 1));
}

export const isUnread = (row: Pick<Notification, 'read_at'>): boolean => row.read_at == null;
export const unreadCount = (rows: readonly Pick<Notification, 'read_at'>[]): number => rows.filter(isUnread).length;

/** The glyph by type (DESIGN B10). Unknown types get a generic bell. */
export function noticeIcon(type: string): string {
  return { eat_soon: '🍎', low_stock: '📉', task_due: '🔧', warranty: '🧾', activity: '💬' }[type] ?? '🔔';
}

/**
 * Where a tap goes: an eat-soon notice opens the pantry item it names (PANT-16 AC2) and a task-due notice opens the
 * task it names (MAINT-08 AC1). Null when the notice has no destination, or its module is off (X7), so the row only
 * marks itself read.
 */
export function noticeTarget(row: Pick<Notification, 'type' | 'data'>, modules: Modules): string | null {
  const itemId = row.data?.pantry_item_id;
  if (row.type === 'eat_soon' && typeof itemId === 'string' && itemId && modules.pantry) return `/pantry?item=${encodeURIComponent(itemId)}`;
  const taskId = row.data?.task_id;
  if (row.type === 'task_due' && typeof taskId === 'string' && taskId && modules.maintenance) return `/maintenance/tasks/${encodeURIComponent(taskId)}`;
  const assetId = row.data?.asset_id;
  if (row.type === 'warranty' && typeof assetId === 'string' && assetId && modules.maintenance) return `/maintenance/assets/${encodeURIComponent(assetId)}`;
  return null;
}

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

/** "Just now", "5 min ago", "3 h ago", "Yesterday", then the date. */
export function timeLabel(createdAt: string, now: Date, locale?: string): string {
  const elapsed = Math.max(0, now.getTime() - new Date(createdAt).getTime());
  if (elapsed < MINUTE) return 'Just now';
  if (elapsed < HOUR) return `${Math.floor(elapsed / MINUTE)} min ago`;
  if (elapsed < DAY) return `${Math.floor(elapsed / HOUR)} h ago`;
  if (elapsed < 2 * DAY) return 'Yesterday';
  return new Date(createdAt).toLocaleDateString(locale, { day: 'numeric', month: 'short' });
}

export type ReadDeps = { uuid: () => string; now: () => string };

// SPEC §6.2 envelope with a partial `data`: the server allows only `read_at` for this table.
function readEnvelope(rowId: string, deps: ReadDeps) {
  const at = deps.now();
  return { id: deps.uuid(), table: 'notification', op: 'upsert' as const, row_id: rowId, data: { read_at: at }, client_ts: at };
}

/** Sets `read_at` locally and queues the upsert in one transaction, for every id that is still unread. Returns how many. */
export async function markRead(db: HouseholdDb, ids: readonly string[], deps: ReadDeps): Promise<number> {
  return db.transaction('rw', db.notification, db.outbox, async () => {
    let count = 0;
    for (const id of ids) {
      const row = await db.notification.get(id);
      if (!row || !isUnread(row)) continue;
      const envelope = readEnvelope(id, deps);
      await db.notification.update(id, { read_at: envelope.data.read_at });
      const entry: OutboxRow = { table: 'notification', op: 'upsert', payload: envelope };
      await db.outbox.add(entry);
      count++;
    }
    return count;
  });
}

/** "Mark all read" (AC3). */
export async function markAllRead(db: HouseholdDb, householdId: string, deps: ReadDeps): Promise<number> {
  const rows = await db.notification.where('household_id').equals(householdId).toArray();
  return markRead(
    db,
    rows.filter(isUnread).map((r) => r.id),
    deps,
  );
}
