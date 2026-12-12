import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { AttachmentPicker } from '../core/AttachmentPicker.tsx';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { formatDay } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { Sheet } from '../ui/Sheet.tsx';
import { UndoToast } from '../ui/UndoToast.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { liveContractors } from './Contractors.ts';
import { deleteLog, logFormOf, money, saveLog, UNDO_MS, validateLog, whoName, type LogForm } from './Log.ts';
import styles from './Tasks.module.css';

function EditForm({ initial, me, members, contractors, onSave }: { initial: LogForm; me: string | null; members: ReturnType<typeof readMembersCache> & object; contractors: { id: string; name: string }[]; onSave: (f: LogForm) => Promise<void> }) {
  const [form, setForm] = useState(initial);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const problem = validateLog(form);
  const set = (k: keyof LogForm) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const others = members.filter((r) => r.member.user_id !== me);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (problem.doneAt || problem.cost || busy) return;
    setBusy(true);
    setFailed(false);
    try {
      await onSave(form);
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form id="log-edit" className={styles.form} onSubmit={(e) => void submit(e)}>
      <label className={styles.field}>
        Date
        <input type="date" value={form.doneAt} onChange={set('doneAt')} aria-invalid={touched && problem.doneAt != null} />
      </label>
      {touched && problem.doneAt ? <p role="alert">Pick the day it was done</p> : null}
      <label className={styles.field}>
        Done by
        <select value={form.doneBy} onChange={set('doneBy')}>
          {me ? <option value={me}>Me</option> : null}
          {others.map((r) => (
            <option key={r.member.user_id} value={r.member.user_id}>
              {r.profile?.display_name ?? 'Member'}
            </option>
          ))}
          {form.doneBy && form.doneBy !== me && !others.some((r) => r.member.user_id === form.doneBy) ? <option value={form.doneBy}>Member</option> : null}
          <option value="">Nobody</option>
        </select>
      </label>
      <label className={styles.field}>
        Contractor
        <select value={form.contractorId} onChange={set('contractorId')}>
          <option value="">None</option>
          {contractors.map((c) => (
            <option key={c.id} value={c.id}>
              {c.name}
            </option>
          ))}
        </select>
      </label>
      <label className={styles.field}>
        Cost
        <input value={form.cost} onChange={set('cost')} inputMode="decimal" autoComplete="off" aria-invalid={touched && problem.cost != null} />
      </label>
      {touched && problem.cost ? <p role="alert">Use an amount like 49.90</p> : null}
      <label className={styles.field}>
        Notes
        <textarea value={form.notes} onChange={set('notes')} rows={3} />
      </label>
      {failed ? <p role="alert">Could not save the entry. Try again.</p> : null}
      <button type="submit" className={styles.primary} disabled={busy}>
        Save
      </button>
    </form>
  );
}

// DESIGN E7: links to the task and asset, the facts, the notes, the photos, Edit and Delete. Everything is a local read or an outbox write.
export function LogDetail() {
  const { id = '' } = useParams();
  const { status, db, household, modules } = useHousehold();
  const { session } = useAuth();
  const sync = useSync();
  const navigate = useNavigate();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [editing, setEditing] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const data = useLiveQuery(async () => {
    if (!db || !householdId) return undefined;
    const log = (await db.maint_log.get(id)) ?? null;
    const task = log?.task_id ? ((await db.maint_task.get(log.task_id)) ?? null) : null;
    const asset = log?.asset_id ? ((await db.asset.get(log.asset_id)) ?? null) : null;
    const contractors = liveContractors(await db.contractor.where('household_id').equals(householdId).toArray());
    return { log, task, asset, contractors };
  }, [db, householdId, id]);
  const members = useMemo(() => (householdId ? (readMembersCache(householdId) ?? []) : []), [householdId]);

  // A delete is written once the undo window passes. Leaving the screen (or the page) writes what is still waiting.
  useEffect(() => {
    const flush = () => {
      if (timer.current && db) {
        clearTimeout(timer.current);
        timer.current = null;
        void deleteLog(db, deps, id).catch(() => undefined);
      }
    };
    window.addEventListener('pagehide', flush);
    return () => {
      window.removeEventListener('pagehide', flush);
      flush();
    };
  }, [db, deps, id]);

  if (status !== 'ready' || !modules.maintenance || data === undefined || !db || !householdId) return null;
  const back = (
    <Link to="/maintenance/log" className={styles.back}>
      Log
    </Link>
  );
  const { log, task, asset, contractors } = data;
  if (!deleting && (log === null || log.deleted_at != null)) {
    return (
      <div className={styles.house}>
        {back}
        <p>This entry is not here any more.</p>
      </div>
    );
  }
  if (!log) return null;

  const me = session?.user.id ?? null;
  const currency = household?.currency ?? 'EUR';
  const who = whoName(log.done_by, me, members);
  const contractor = contractors.find((c) => c.id === log.contractor_id);
  const fact = (label: string, value: string | null | undefined) =>
    value ? (
      <>
        <dt>{label}</dt>
        <dd>{value}</dd>
      </>
    ) : null;

  const startDelete = () => {
    setDeleting(true);
    timer.current = setTimeout(() => {
      timer.current = null;
      void deleteLog(db, deps, log.id).then(() => navigate('/maintenance/log', { replace: true }));
    }, UNDO_MS);
  };
  const undo = () => {
    if (timer.current) clearTimeout(timer.current);
    timer.current = null;
    setDeleting(false);
  };

  return (
    <div className={styles.house} data-testid="log-detail">
      {back}
      <div className={styles.head}>
        <h2 className={styles.heading}>{task?.title ?? 'Log entry'}</h2>
        <button type="button" className={styles.secondary} onClick={() => setEditing(true)} disabled={deleting}>
          Edit
        </button>
      </div>
      {task ? <Link to={`/maintenance/tasks/${task.id}`}>Task: {task.title}</Link> : null}
      {asset ? <Link to={`/maintenance/assets/${asset.id}`}>{asset.name}</Link> : null}
      <dl className={styles.facts}>
        {fact('Date', formatDay(log.done_at))}
        {fact('Done by', who)}
        {fact('Contractor', contractor?.name)}
        {fact('Cost', log.cost == null ? null : money(log.cost, currency))}
        {fact('Notes', log.notes)}
      </dl>
      <section className={styles.section} aria-label="Photos">
        <h3 className={styles.sectionHead}>Photos</h3>
        <AttachmentPicker householdId={householdId} entity="maint_log" entityId={log.id} enabled={modules.maintenance} photoOnly removable />
      </section>
      <button type="button" className={styles.secondary} onClick={startDelete} disabled={deleting}>
        Delete entry
      </button>
      {deleting ? <UndoToast message="Deleted entry" onUndo={undo} /> : null}
      {editing ? (
        <Sheet title="Edit entry" onClose={() => setEditing(false)}>
          <EditForm
            initial={logFormOf(log)}
            me={me}
            members={members}
            contractors={contractors}
            onSave={async (form) => {
              await saveLog(db, deps, { id: log.id, form });
              setEditing(false);
            }}
          />
        </Sheet>
      ) : null}
    </div>
  );
}
