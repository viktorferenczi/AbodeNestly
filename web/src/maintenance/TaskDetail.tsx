import { useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { todayISO } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { liveAssets } from './Assets.ts';
import { assigneeOf, reminderNote } from './Assignee.ts';
import { MarkDoneSheet } from './MarkDoneSheet.tsx';
import { TaskFormFields } from './TaskSheet.tsx';
import { saveTask, scheduleLine, taskFormOf, type TaskForm } from './Tasks.ts';
import styles from './Tasks.module.css';

// DESIGN E3, MAINT-03 part: title, asset link, schedule line, description, edit. Assignee (MAINT-15) and consumables (MAINT-16) are other stories.
export function TaskDetail() {
  const { id = '' } = useParams();
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const { session } = useAuth();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [editing, setEditing] = useState(false);
  const [marking, setMarking] = useState(false);
  const task = useLiveQuery(async () => (db ? ((await db.maint_task.get(id)) ?? null) : undefined), [db, id]);
  const assets = useLiveQuery(async () => (db && householdId ? liveAssets(await db.asset.where('household_id').equals(householdId).toArray()) : []), [db, householdId]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || task === undefined || !db || !householdId) return null;
  const back = (
    <Link to="/maintenance/tasks" className={styles.back}>
      Tasks
    </Link>
  );
  if (task === null || task.deleted_at != null) {
    return (
      <div className={styles.house}>
        {back}
        <p>This task is not here any more.</p>
      </div>
    );
  }

  const today = todayISO();
  const assignee = assigneeOf(task, session?.user.id ?? null, readMembersCache(householdId) ?? []);
  const asset = (assets ?? []).find((a) => a.id === task.asset_id);
  const save = async (form: TaskForm) => {
    await saveTask(db, deps, { householdId, id: task.id, form });
    setEditing(false);
  };

  return (
    <div className={styles.house} data-testid="task-detail">
      {back}
      <div className={styles.head}>
        <h2 className={styles.heading}>{task.title}</h2>
        <button type="button" className={styles.secondary} onClick={() => setEditing(true)}>
          Edit
        </button>
      </div>
      <p data-testid="schedule-line">{scheduleLine(task, today)}</p>
      {asset ? <Link to={`/maintenance/assets/${asset.id}`}>{asset.name}</Link> : null}
      {assignee ? (
        <p className={styles.assignee} data-testid="assignee">
          <span className={styles.avatar} aria-hidden="true">
            {assignee.initials}
          </span>
          <span>{assignee.isMe ? 'Me' : assignee.name}</span>
        </p>
      ) : null}
      <p data-testid="reminder-note">{reminderNote(assignee)}</p>
      {task.description ? <p>{task.description}</p> : null}
      <button type="button" className={styles.primary} onClick={() => setMarking(true)}>
        Mark done
      </button>
      <Link to="/maintenance/log">Log</Link>
      {marking ? <MarkDoneSheet task={task} onClose={() => setMarking(false)} /> : null}
      {editing ? (
        <Sheet title="Edit task" onClose={() => setEditing(false)}>
          <TaskFormFields key={task.id} id="task-edit" initial={taskFormOf(task)} assets={assets ?? []} today={today} onSave={save} />
        </Sheet>
      ) : null}
    </div>
  );
}
