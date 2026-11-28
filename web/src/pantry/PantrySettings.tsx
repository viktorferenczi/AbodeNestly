import { useMemo, useRef, useState } from 'react';
import { Link } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { ListRow } from '../ui/ListRow.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { LocationSheet } from './LocationSheet.tsx';
import { countLabel, createLocation, isDefaultsOnly, KIND_LABEL, locationRows, renameLocation } from './Locations.ts';
import styles from './Pantry.module.css';

type Sheet = { mode: 'new' } | { mode: 'rename'; id: string; name: string } | null;

// DESIGN D4. Reads only the local database; every write goes through the outbox, so it all works offline.
export function PantrySettings() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const householdId = household?.id;
  const [sheet, setSheet] = useState<Sheet>(null);
  const syncRef = useRef(sync);
  syncRef.current = sync;

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [locations, items] = await Promise.all([
      db.location.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
    ]);
    return { locations, items };
  }, [db, householdId]);

  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const rows = useMemo(() => (data ? locationRows(data.locations, data.items) : null), [data]);

  if (status !== 'ready' || !modules.pantry || !rows || !data || !db || !householdId) return null;

  const defaultsOnly = isDefaultsOnly(data.locations);

  return (
    <div className={styles.pantry} data-testid="pantry-settings">
      <Link to="/pantry" className={styles.back}>
        Pantry
      </Link>
      <h2 className={styles.heading}>Pantry settings</h2>
      <section aria-labelledby="locations-h" className={styles.section}>
        <div className={styles.head}>
          <h3 id="locations-h" className={styles.subheading}>
            Locations
          </h3>
          <button type="button" className={styles.plus} aria-label="Add location" onClick={() => setSheet({ mode: 'new' })}>
            +
          </button>
        </div>
        <ul className={styles.rows} aria-label="Locations">
          {rows.map((l) => (
            <ListRow
              key={l.id}
              title={l.name}
              // The kind says what sort of place it is (D4's kind icon, as text); it would only repeat a default's own name.
              chip={l.name.toLowerCase() === KIND_LABEL[l.kind].toLowerCase() ? undefined : KIND_LABEL[l.kind]}
              subtitle={countLabel(l.count) ?? undefined}
              onOpen={() => setSheet({ mode: 'rename', id: l.id, name: l.name })}
            />
          ))}
        </ul>
        {defaultsOnly ? <p className={styles.caption}>Add a place like the garage shelf or the wine fridge.</p> : null}
      </section>
      {sheet ? (
        <LocationSheet
          locations={data.locations}
          editing={sheet.mode === 'rename' ? { id: sheet.id, name: sheet.name } : undefined}
          onClose={() => setSheet(null)}
          onSave={async ({ name, kind }) => {
            if (sheet.mode === 'rename') {
              if (name.trim() !== sheet.name) await renameLocation(db, deps, sheet.id, name);
            } else await createLocation(db, deps, { householdId, name, kind });
            setSheet(null);
          }}
        />
      ) : null}
    </div>
  );
}
