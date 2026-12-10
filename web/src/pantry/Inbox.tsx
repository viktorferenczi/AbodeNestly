import type { Notification } from '@abodenestly/contract';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { useApi } from '../core/api/ApiProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { browserPushDeps, enablePush, type PushDeps, type PushPermission } from '../core/Push.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { inboxRows, isUnread, markAllRead, markRead, noticeIcon, noticeTarget, timeLabel, unreadCount, type ReadDeps } from './Inbox.ts';
import styles from './Inbox.module.css';

const readDeps: ReadDeps = { uuid: () => crypto.randomUUID(), now: () => new Date().toISOString() };

/** The household's notices from the local database, newest first. Works offline (AC5). */
function useNotices(): Notification[] | undefined {
  const { db, household } = useHousehold();
  const householdId = household?.id;
  return useLiveQuery(async () => {
    if (!db || !householdId) return [];
    return inboxRows(await db.notification.where('household_id').equals(householdId).toArray());
  }, [db, householdId]);
}

// DESIGN B10: the bell in the top bar, with how many notices are unread.
export function InboxBell() {
  const rows = useNotices();
  const unread = rows ? unreadCount(rows) : 0;
  return (
    <Link to="/inbox" aria-label={unread ? `Notifications, ${unread} unread` : 'Notifications'} className={styles.bell} data-testid="inbox.bell">
      🔔
      {unread ? (
        <span className={styles.badge} aria-hidden="true" data-testid="inbox.badge">
          {unread > 99 ? '99+' : unread}
        </span>
      ) : null}
    </Link>
  );
}

// DESIGN B10: states empty and populated. Reached from the bell; not gated by a module, because it also holds other types.
export function Inbox({ push }: { push?: PushDeps }) {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const api = useApi();
  const navigate = useNavigate();
  const rows = useNotices();
  const pushDeps = push ?? browserPushDeps(api);
  const [permission, setPermission] = useState<PushPermission>(() => pushDeps.permission());

  if (status !== 'ready' || !db || !household || !rows) return null;
  const unread = unreadCount(rows);
  const now = new Date();

  const onAll = async () => {
    if (await markAllRead(db, household.id, readDeps)) void sync.kick();
  };
  const onOpen = async (row: Notification) => {
    if (isUnread(row) && (await markRead(db, [row.id], readDeps))) void sync.kick();
    const target = noticeTarget(row, modules);
    if (target) navigate(target);
  };
  const onEnable = async () => {
    await enablePush(pushDeps);
    setPermission(pushDeps.permission());
  };

  return (
    <div className={styles.inbox} data-testid="inbox">
      <div className={styles.head}>
        <h2 className={styles.heading}>Notifications</h2>
        <button type="button" className={styles.action} disabled={unread === 0} onClick={() => void onAll()} data-testid="inbox.markAll">
          Mark all read
        </button>
      </div>
      {permission === 'default' ? (
        <button type="button" className={styles.action} onClick={() => void onEnable()} data-testid="inbox.enable">
          Turn on notifications
        </button>
      ) : null}
      {rows.length === 0 ? (
        <div data-testid="inbox.empty">
          <EmptyState title="No notifications" text="Reminders, like food that expires soon, show up here." />
        </div>
      ) : (
        <ul className={styles.list} aria-live="polite">
          {rows.map((row) => (
            <li key={row.id}>
              <button
                type="button"
                className={styles.row}
                data-unread={isUnread(row)}
                data-testid="inbox.row"
                onClick={() => void onOpen(row)}
              >
                <span className={styles.icon} aria-hidden="true">
                  {noticeIcon(row.type)}
                </span>
                <span className={styles.text}>
                  <span className={styles.title}>
                    {row.title}
                    {isUnread(row) ? <span className={styles.hidden}> (unread)</span> : null}
                  </span>
                  <span className={styles.body}>{row.body}</span>
                </span>
                <span className={styles.time}>{timeLabel(row.created_at, now)}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
