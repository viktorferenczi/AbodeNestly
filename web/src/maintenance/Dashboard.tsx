import { useMemo, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import type { MaintTask } from '@abodenestly/contract';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { todayISO } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { liveAssets } from './Assets.ts';
import { dashboardSections, dashboardState } from './Dashboard.ts';
import { MarkDoneSheet } from './MarkDoneSheet.tsx';
import { TaskFormFields } from './TaskSheet.tsx';
import { liveTasks, newTaskForm, saveTask, scheduleLine, type TaskForm } from './Tasks.ts';
import styles from './Tasks.module.css';

// DESIGN E1: Overdue, Due this month and Upcoming from the local tasks, so it works offline. Tap opens E3, swipe right (or Done) opens E4.
export function Dashboard() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const navigate = useNavigate();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [adding, setAdding] = useState(false);
  const [marking, setMarking] = useState<MaintTask | null>(null);
  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [tasks, assets] = await Promise.all([db.maint_task.where('household_id').equals(householdId).toArray(), db.asset.where('household_id').equals(householdId).toArray()]);
    return { tasks: liveTasks(tasks), assets: liveAssets(assets) };
  }, [db, householdId]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || !data || !db || !householdId) return null;
  const today = todayISO();
  const sections = dashboardSections(data.tasks, today);
  const state = dashboardState(sections, data.tasks.length, data.assets.length);
  const assetName = (id: string | null) => data.assets.find((a) => a.id === id)?.name;

  const create = async (form: TaskForm) => {
    const id = await saveTask(db, deps, { householdId, form });
    setAdding(false);
    navigate(`/maintenance/tasks/${id}`);
  };

  const rows = (tasks: MaintTask[], label: string, overdue = false) => (
    <ul className={styles.rows} aria-label={label}>
      {tasks.map((t) => (
        <ListRow
          key={t.id}
          title={t.title}
          chip={assetName(t.asset_id)}
          caption={scheduleLine(t, today)}
          captionTone={overdue ? 'danger' : undefined}
          onOpen={() => navigate(`/maintenance/tasks/${t.id}`)}
          onSwipeRight={() => setMarking(t)}
          actions={
            <button type="button" className={styles.secondary} aria-label={`Mark ${t.title} done`} onClick={() => setMarking(t)}>
              Done
            </button>
          }
        />
      ))}
    </ul>
  );
  const section = (title: string, tasks: MaintTask[], overdue = false) =>
    tasks.length === 0 ? null : (
      <section className={styles.section} aria-label={title}>
        <h3 className={overdue ? styles.danger : styles.sectionHead}>
          {title} ({tasks.length})
        </h3>
        {rows(tasks, title, overdue)}
      </section>
    );

  return (
    <div className={styles.house} data-testid="maintenance-dashboard" data-state={state}>
      <div className={styles.head}>
        <h2 className={styles.heading}>Maintenance</h2>
        <button type="button" className={styles.plus} aria-label="New task" onClick={() => setAdding(true)}>
          +
        </button>
      </div>
      {state === 'empty' ? (
        <EmptyState
          title="Add your first asset or task"
          text="Keep track of what needs doing around the house, and when it is next due."
          action={
            <span className={styles.filters}>
              <Link to="/maintenance/assets" className={styles.secondary}>
                Add an asset
              </Link>
              <button type="button" className={styles.primary} onClick={() => setAdding(true)}>
                Add a task
              </button>
            </span>
          }
        />
      ) : (
        <>
          {section('Overdue', sections.overdue, true)}
          {section('Due this month', sections.thisMonth)}
          {state === 'nothing-due' ? <p data-testid="nothing-due">Nothing is due this month. Enjoy it.</p> : null}
          {section('Upcoming', sections.upcoming)}
        </>
      )}
      <nav className={styles.filters} aria-label="Maintenance sections">
        <Link to="/maintenance/tasks">Tasks</Link>
        <Link to="/maintenance/assets">Assets</Link>
        <Link to="/maintenance/log">Log</Link>
        <Link to="/maintenance/contractors">Contractors</Link>
        <Link to="/maintenance/templates">Checklists</Link>
        <Link to="/maintenance/house">House</Link>
      </nav>
      {adding ? (
        <Sheet title="New task" onClose={() => setAdding(false)}>
          <TaskFormFields id="task-new" initial={newTaskForm(today)} assets={data.assets} today={today} onSave={create} />
        </Sheet>
      ) : null}
      {marking ? <MarkDoneSheet task={marking} onClose={() => setMarking(null)} /> : null}
    </div>
  );
}
