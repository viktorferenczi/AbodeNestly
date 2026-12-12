import { useMemo, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { todayISO } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { liveAssets } from './Assets.ts';
import { assigneeOf } from './Assignee.ts';
import { TaskFormFields } from './TaskSheet.tsx';
import { liveTasks, newTaskForm, saveTask, scheduleLine, type TaskForm } from './Tasks.ts';
import styles from './Tasks.module.css';

// DESIGN E2 (MAINT-03 part: rows and "+"; the filter chips come with MAINT-04 and MAINT-15). Local reads, outbox writes: all offline.
export function TasksList() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const { session } = useAuth();
  const navigate = useNavigate();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [adding, setAdding] = useState(false);
  const rows = useLiveQuery(async () => (db && householdId ? liveTasks(await db.maint_task.where('household_id').equals(householdId).toArray()) : null), [db, householdId]);
  const assets = useLiveQuery(async () => (db && householdId ? liveAssets(await db.asset.where('household_id').equals(householdId).toArray()) : []), [db, householdId]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || !rows || !db || !householdId) return null;
  const today = todayISO();
  const members = readMembersCache(householdId) ?? [];
  const assetName = (id: string | null) => (assets ?? []).find((a) => a.id === id)?.name;

  const create = async (form: TaskForm) => {
    const id = await saveTask(db, deps, { householdId, form });
    setAdding(false);
    navigate(`/maintenance/tasks/${id}`);
  };

  return (
    <div className={styles.house} data-testid="tasks">
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Tasks</h2>
        <button type="button" className={styles.plus} aria-label="New task" onClick={() => setAdding(true)}>
          +
        </button>
      </div>
      {rows.length === 0 ? (
        <EmptyState
          title="No tasks yet"
          text="Set up the jobs your house needs, and see when each one is next due."
          action={
            <button type="button" className={styles.primary} onClick={() => setAdding(true)}>
              Add a task
            </button>
          }
        />
      ) : (
        <ul className={styles.rows} aria-label="Tasks">
          {rows.map((t) => (
            <ListRow key={t.id} title={t.title} chip={assetName(t.asset_id)} caption={scheduleLine(t, today)} trailing={assigneeOf(t, session?.user.id ?? null, members)?.initials} onOpen={() => navigate(`/maintenance/tasks/${t.id}`)} />
          ))}
        </ul>
      )}
      {adding ? (
        <Sheet title="New task" onClose={() => setAdding(false)}>
          <TaskFormFields id="task-new" initial={newTaskForm(today)} assets={assets ?? []} today={today} onSave={create} />
        </Sheet>
      ) : null}
    </div>
  );
}
