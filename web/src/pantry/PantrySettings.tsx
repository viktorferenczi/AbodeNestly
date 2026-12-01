import type { Category } from '@abodenestly/contract';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { ListRow } from '../ui/ListRow.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { CategorySheet } from './CategorySheet.tsx';
import { LocationSheet } from './LocationSheet.tsx';
import { categoryRows, createCategory, deleteCategory, isDefaultsOnly as categoriesDefaultsOnly, updateCategory } from './Categories.ts';
import { countLabel, createLocation, isDefaultsOnly, KIND_LABEL, locationRows, renameLocation } from './Locations.ts';
import styles from './Pantry.module.css';

type Sheet = { mode: 'new' } | { mode: 'rename'; id: string; name: string } | null;
type CategorySheetState = { mode: 'new' } | { mode: 'edit'; category: Category } | null;

// DESIGN D4. Reads only the local database; every write goes through the outbox, so it all works offline.
export function PantrySettings() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const householdId = household?.id;
  const [sheet, setSheet] = useState<Sheet>(null);
  const [categorySheet, setCategorySheet] = useState<CategorySheetState>(null);
  const syncRef = useRef(sync);
  syncRef.current = sync;

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [locations, categories, items] = await Promise.all([
      db.location.where('household_id').equals(householdId).toArray(),
      db.category.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
    ]);
    return { locations, categories, items };
  }, [db, householdId]);

  // The category was deleted elsewhere (a pull) while its sheet was open: drop the sheet so Save cannot patch a dead row.
  const editedId = categorySheet?.mode === 'edit' ? categorySheet.category.id : null;
  const gone = editedId != null && data != null && !data.categories.some((c) => c.id === editedId && c.deleted_at == null);
  useEffect(() => {
    if (gone) setCategorySheet(null);
  }, [gone]);

  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const rows = useMemo(() => (data ? locationRows(data.locations, data.items) : null), [data]);
  const categoryList = useMemo(() => (data ? categoryRows(data.categories) : []), [data]);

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
      <section aria-labelledby="categories-h" className={styles.section}>
        <div className={styles.head}>
          <h3 id="categories-h" className={styles.subheading}>
            Categories
          </h3>
          <button type="button" className={styles.plus} aria-label="Add category" onClick={() => setCategorySheet({ mode: 'new' })}>
            +
          </button>
        </div>
        <ul className={styles.rows} aria-label="Categories">
          {categoryList.map((c) => (
            <ListRow
              key={c.id}
              title={c.name}
              subtitle={c.label}
              onOpen={() => {
                const category = data.categories.find((x) => x.id === c.id);
                if (category) setCategorySheet({ mode: 'edit', category });
              }}
            />
          ))}
        </ul>
        {categoriesDefaultsOnly(data.categories) ? (
          <p className={styles.caption}>Add a category like Leftovers, with how long it usually keeps.</p>
        ) : null}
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
      {categorySheet && !gone ? (
        <CategorySheet
          categories={data.categories}
          editing={categorySheet.mode === 'edit' ? categorySheet.category : undefined}
          onClose={() => setCategorySheet(null)}
          onSave={async ({ name, shelfDays }) => {
            if (categorySheet.mode === 'edit') await updateCategory(db, deps, categorySheet.category, { name, shelfDays });
            else await createCategory(db, deps, { householdId, name, shelfDays });
            setCategorySheet(null);
          }}
          onDelete={
            categorySheet.mode === 'edit'
              ? async () => {
                  await deleteCategory(db, deps, categorySheet.category.id);
                  setCategorySheet(null);
                }
              : undefined
          }
        />
      ) : null}
    </div>
  );
}
