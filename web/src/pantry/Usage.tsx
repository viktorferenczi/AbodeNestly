import { useMemo } from 'react';
import { Link } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { EmptyState } from '../ui/EmptyState.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { barHeights, BAR_WEEKS, perWeekLabel, restockedLabel, usageModel } from './Usage.ts';
import styles from './Pantry.module.css';

// DESIGN D5. Reads only the local database (items and pulled movements), so it works offline; it never calls GET /pantry/usage.
export function Usage() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [items, movements] = await Promise.all([
      db.pantry_item.where('household_id').equals(householdId).toArray(),
      db.pantry_movement.where('household_id').equals(householdId).toArray(),
    ]);
    return { items, movements };
  }, [db, householdId]);

  const model = useMemo(() => (data ? usageModel(data.items, data.movements, new Date()) : null), [data]);

  if (status !== 'ready' || !modules.pantry || !model) return null;

  return (
    <div className={styles.pantry} data-testid="usage">
      <Link to="/pantry" className={styles.back}>
        Pantry
      </Link>
      <h2 className={styles.heading}>Usage</h2>
      {model.state === 'insufficient-data' ? (
        <EmptyState title="Not enough history yet" text="Usage shows once you have two weeks of adding and using food." />
      ) : (
        <ul className={styles.rows} aria-label="Usage per item">
          {model.rows.map((r) => (
            <li key={r.name_key} className={styles.usageRow}>
              <span className={styles.usageName}>{r.name}</span>
              <span className={styles.usageFigure}>{perWeekLabel(r.per_week, r.unit)}</span>
              <span className={styles.caption}>{restockedLabel(r.last_restocked)}</span>
              <span
                className={styles.bars}
                role="img"
                aria-label={`Used per week over the last ${BAR_WEEKS} weeks, oldest first: ${r.bars.join(', ')}`}
              >
                {barHeights(r.bars).map((h, i) => (
                  <span key={i} className={styles.bar} data-testid="usage-bar" style={{ height: `${Math.max(h, 4)}%` }} />
                ))}
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
