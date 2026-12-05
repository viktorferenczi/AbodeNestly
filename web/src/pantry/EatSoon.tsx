import { useEffect, useMemo, useRef, useState } from 'react';
import type { PantryItem } from '@abodenestly/contract';
import { Link } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { UndoToast } from '../ui/UndoToast.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { eatSoonGroups } from './EatSoon.ts';
import { expiryCaption, expiryState, quantityLabel, todayISO, updateItem } from './Items.ts';
import { PantryItemSheet } from './PantryItemSheet.tsx';
import { useDeferredFinish } from './useDeferredFinish.ts';
import styles from './Pantry.module.css';

// DESIGN D3. Reads only the local database; Used and Discard go through the outbox, so it all works offline.
export function EatSoon() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;
  const sync = useSync();
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [editing, setEditing] = useState<PantryItem | null>(null);

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [locations, categories, items, conversions] = await Promise.all([
      db.location.where('household_id').equals(householdId).toArray(),
      db.category.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
      db.unit_conversion.where('household_id').equals(householdId).toArray(),
    ]);
    return { locations, categories, items, conversions };
  }, [db, householdId]);

  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const { pending, defer, undo } = useDeferredFinish(db, deps);

  // The row was deleted elsewhere while its sheet was open: drop the sheet.
  const gone = editing != null && data != null && !data.items.some((i) => i.id === editing.id && i.deleted_at == null);
  useEffect(() => {
    if (gone) setEditing(null);
  }, [gone]);

  if (status !== 'ready' || !modules.pantry || !data || !db || !householdId) return null;

  const today = todayISO();
  const hidden = new Set(pending.map((p) => p.id));
  const groups = eatSoonGroups(
    data.items.filter((i) => !hidden.has(i.id)),
    today,
  );

  return (
    <div className={styles.pantry} data-testid="eat-soon">
      <Link to="/pantry" className={styles.back}>
        Pantry
      </Link>
      <h2 className={styles.heading}>Eat soon</h2>
      {groups.length === 0 ? (
        <EmptyState title="Nothing expiring this week" text="Food that expires in the next 7 days shows up here." />
      ) : (
        groups.map((g) => (
          <section key={g.key} className={styles.section} aria-labelledby={`eat-soon-${g.key}`}>
            <h3 id={`eat-soon-${g.key}`} className={styles.subheading}>
              {g.title}
            </h3>
            <ul className={styles.rows} aria-labelledby={`eat-soon-${g.key}`}>
              {g.items.map((i) => {
                const state = expiryState(i.expires_at, today);
                return (
                  <ListRow
                    key={i.id}
                    title={i.name}
                    trailing={quantityLabel(Math.max(0, i.quantity), i.unit)}
                    caption={expiryCaption(i.expires_at, today) ?? undefined}
                    captionTone={state === 'expired' ? 'danger' : 'warn'}
                    onOpen={() => setEditing(i)}
                    actions={
                      <>
                        <button type="button" aria-label={`Used ${i.name}`} onClick={() => defer({ id: i.id, name: i.name, reason: 'used' })}>
                          Used
                        </button>
                        <button type="button" aria-label={`Discard ${i.name}`} onClick={() => defer({ id: i.id, name: i.name, reason: 'discarded' })}>
                          Discard
                        </button>
                      </>
                    }
                  />
                );
              })}
            </ul>
          </section>
        ))
      )}
      {pending.map((p, index) => (
        <UndoToast key={p.id} index={pending.length - 1 - index} message={`${p.reason === 'used' ? 'Used' : 'Discarded'} ${p.name}`} onUndo={() => undo(p.id)} />
      ))}
      {editing && !gone ? (
        <PantryItemSheet
          item={editing}
          locations={data.locations}
          categories={data.categories}
          conversions={data.conversions}
          defaultLocationId=""
          today={today}
          shoppingOn={modules.shopping}
          onClose={() => setEditing(null)}
          onDelete={() => {
            defer({ id: editing.id, name: editing.name, reason: 'discarded' });
            setEditing(null);
          }}
          onSave={async (fields) => {
            await updateItem(db, deps, editing, fields);
            setEditing(null);
          }}
        />
      ) : null}
    </div>
  );
}
