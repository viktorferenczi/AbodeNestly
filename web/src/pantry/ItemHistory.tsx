import { useState } from 'react';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { deltaLabel, HISTORY_PAGE, historyRows, reasonWord } from './History.ts';
import styles from './Pantry.module.css';

const when = (iso: string) =>
  new Intl.DateTimeFormat(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }).format(new Date(iso));

/** DESIGN D2 "History" (edit state only): reads the local DB, so it works offline. */
export function ItemHistory({ itemId, unit }: { itemId: string; unit: string | null }) {
  const { db, household } = useHousehold();
  const { session } = useAuth();
  const [pages, setPages] = useState(1);
  const data = useLiveQuery(async () => {
    if (!db) return null;
    const [pulled, queued, failed] = await Promise.all([
      db.pantry_movement.where('[pantry_item_id+created_at]').between([itemId, ''], [itemId, '￿']).toArray(),
      db.outbox.toArray(),
      db.outbox_failed.toArray(),
    ]);
    return { pulled, queued: [...queued, ...failed] };
  }, [db, itemId]);
  if (!data) return null;
  const members = household ? readMembersCache(household.id) : null;
  const rows = historyRows(data.pulled, data.queued, itemId, members, session?.user.id ?? null);
  const shown = rows.slice(0, pages * HISTORY_PAGE);
  return (
    <section className={styles.history} aria-labelledby={`history-${itemId}`}>
      <h3 id={`history-${itemId}`}>History</h3>
      {rows.length === 0 ? (
        <p className={styles.hint}>No history yet</p>
      ) : (
        <ul className={styles.historyList}>
          {shown.map((r) => (
            <li key={r.id} className={styles.historyRow}>
              <span>{when(r.created_at)}</span>
              <strong>{deltaLabel(r.delta, unit)}</strong>
              <span>{reasonWord(r.reason)}</span>
              <span>{r.who}</span>
              {r.pending ? <span className={styles.historyPending}>Waiting to sync</span> : null}
            </li>
          ))}
        </ul>
      )}
      {rows.length > shown.length ? (
        <button type="button" onClick={() => setPages((p) => p + 1)}>
          Show older
        </button>
      ) : null}
    </section>
  );
}
