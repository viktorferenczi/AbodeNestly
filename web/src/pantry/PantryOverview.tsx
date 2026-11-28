import { useMemo } from 'react';
import { Link, useSearchParams } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { EmptyState } from '../ui/EmptyState.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { itemsIn, locationRows } from './Locations.ts';
import styles from './Pantry.module.css';

// DESIGN D1, location part only (PANT-01). Items, chips, search and quick add arrive with PANT-02, -05 and -06.
export function PantryOverview() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;
  const [params, setParams] = useSearchParams();

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [locations, items] = await Promise.all([
      db.location.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
    ]);
    return { locations, items };
  }, [db, householdId]);

  const rows = useMemo(() => (data ? locationRows(data.locations, data.items) : null), [data]);

  if (status !== 'ready' || !modules.pantry || !rows || !data) return null;

  // An id that no longer names a live location (deleted elsewhere, or a stale link) falls back to All.
  const asked = params.get('location');
  const selected = rows.some((r) => r.id === asked) ? asked : null;
  const shown = itemsIn(data.items, selected);
  const pick = (id: string | null) => setParams(id ? { location: id } : {}, { replace: true });
  const segments = [{ id: null as string | null, name: 'All' }, ...rows];

  return (
    <div className={styles.pantry} data-testid="pantry">
      <div className={styles.head}>
        <h2 className={styles.heading}>Pantry</h2>
        <Link to="/pantry/settings" className={styles.link}>
          Settings
        </Link>
      </div>
      <div role="radiogroup" aria-label="Location" className={styles.segments}>
        {segments.map((s) => (
          <button
            key={s.id ?? 'all'}
            type="button"
            role="radio"
            aria-checked={s.id === selected}
            className={styles.segment}
            onClick={() => pick(s.id)}
          >
            {s.name}
          </button>
        ))}
      </div>
      {shown.length === 0 ? <EmptyState title="Add what's in your fridge" text="Keep track of what you have at home, and what is about to run out." /> : null}
    </div>
  );
}
