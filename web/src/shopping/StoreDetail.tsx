import { useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { EmptyState } from '../ui/EmptyState.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { aisleRows, moveTarget, nameLookup, placeItem, resetLearning } from './AisleOrder.ts';
import styles from './StoreDetail.module.css';

// DESIGN C5. Reads only the local database. The learned rows have no id, so /sync cannot carry a change: a drag or a
// reset is a direct write that needs a network, and the screen says so when it fails.
export function StoreDetail() {
  const { id = '' } = useParams();
  const { status, db, household, modules } = useHousehold();
  const { client } = useAuth();
  const householdId = household?.id;
  const [dragging, setDragging] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [store, orders, items] = await Promise.all([
      db.store.get(id),
      db.store_item_order.where('household_id').equals(householdId).toArray(),
      db.list_item.where('household_id').equals(householdId).toArray(),
    ]);
    return { store, orders, items };
  }, [db, householdId, id]);

  const rows = useMemo(() => (data ? aisleRows(data.orders, id, nameLookup(data.items)) : []), [data, id]);

  if (status !== 'ready' || !modules.shopping || !db || !householdId || !data) return null;
  const store = data.store && data.store.deleted_at == null ? data.store : undefined;

  const fail = (code: string) => setError(code === 'network' ? "You're offline. Changing the order needs a connection." : "Couldn't save the change. Try again.");

  const move = async (from: number, to: number) => {
    const target = moveTarget(from, to, rows.length);
    const row = rows[from];
    if (target === null || !row || busy) return;
    setBusy(true);
    setError(null);
    const res = await placeItem(db, client, { householdId, storeId: id, nameKey: row.nameKey, index: target });
    setBusy(false);
    if (!res.ok) fail(res.error.code);
  };

  const reset = async () => {
    setBusy(true);
    setError(null);
    const res = await resetLearning(db, client, id);
    setBusy(false);
    setConfirming(false);
    if (!res.ok) fail(res.error.code);
  };

  return (
    <div className={styles.detail} data-testid="store-detail">
      <Link to="/shopping/stores" className={styles.back}>
        Stores
      </Link>
      {!store ? (
        <EmptyState title="This store is gone" text="It was deleted. Pick another store from the list." />
      ) : (
        <>
          <h2 className={styles.heading}>{store.name}</h2>
          <p className={styles.explain}>Lists at this store sort in this order. It is learned as you check items off, and you can drag an item to fix it.</p>
          {error ? (
            <p role="alert" className={styles.error}>
              {error}
            </p>
          ) : null}
          {rows.length === 0 ? (
            <EmptyState title="Nothing learned yet" text="Check items off on a list at this store and the order is learned from the way you walk it." />
          ) : (
            <>
              <ol className={styles.rows} aria-label="Aisle order">
                {rows.map((r, index) => (
                  <li
                    key={r.nameKey}
                    className={styles.row}
                    draggable
                    data-dragging={dragging === r.nameKey || undefined}
                    onDragStart={(e) => {
                      setDragging(r.nameKey);
                      // Firefox only starts a drag that carries data; jsdom has no dataTransfer.
                      e.dataTransfer?.setData('text/plain', r.nameKey);
                    }}
                    onDragOver={(e) => e.preventDefault()}
                    onDragEnd={() => setDragging(null)}
                    onDrop={(e) => {
                      e.preventDefault();
                      const from = rows.findIndex((x) => x.nameKey === dragging);
                      setDragging(null);
                      if (from >= 0) void move(from, index);
                    }}
                  >
                    <span className={styles.handle} aria-hidden="true">
                      ⋮⋮
                    </span>
                    <span className={styles.name}>{r.name}</span>
                    <button type="button" className={styles.step} aria-label={`Move ${r.name} up`} disabled={busy || index === 0} onClick={() => void move(index, index - 1)}>
                      ↑
                    </button>
                    <button type="button" className={styles.step} aria-label={`Move ${r.name} down`} disabled={busy || index === rows.length - 1} onClick={() => void move(index, index + 1)}>
                      ↓
                    </button>
                  </li>
                ))}
              </ol>
              {confirming ? (
                <div className={styles.confirm} role="group" aria-label="Confirm reset">
                  <p>Forget the learned order of {store.name}?</p>
                  <button type="button" className={styles.secondary} onClick={() => setConfirming(false)}>
                    Cancel
                  </button>
                  <button type="button" className={styles.danger} disabled={busy} onClick={() => void reset()}>
                    Reset
                  </button>
                </div>
              ) : (
                <button type="button" className={styles.secondary} disabled={busy} onClick={() => setConfirming(true)}>
                  Reset learning
                </button>
              )}
            </>
          )}
        </>
      )}
    </div>
  );
}
