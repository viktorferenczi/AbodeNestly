import { useState, type FormEvent } from 'react';
import type { MaintTask } from '@abodenestly/contract';
import { useApi } from '../core/api/ApiProvider.tsx';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { AttachmentPicker } from '../core/AttachmentPicker.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { todayISO } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { useOnline } from '../ui/useOnline.ts';
import { liveContractors } from './Contractors.ts';
import { markDone, newDoneForm, validateDone, type DoneForm, type DoneOutcome } from './MarkDone.ts';
import { shortDay } from './Tasks.ts';
import styles from './Tasks.module.css';

type Phase = { name: 'new' } | { name: 'saving' } | { name: 'done'; outcome: Extract<DoneOutcome, { status: 'saved' | 'queued' }> };

const ERRORS: Record<Extract<DoneOutcome, { status: 'error' }>['code'], string> = {
  validation: 'The server refused those details. Check the date and cost.',
  not_found: 'This task no longer exists.',
  forbidden: 'You can not mark this task done.',
  module_disabled: 'Maintenance is turned off for this household.',
  unknown: 'Could not save. Try again.',
};

// DESIGN E4: date (today), who (me), contractor, cost, notes, then "Next due" and the photos of the log it made.
export function MarkDoneSheet({ task, onClose }: { task: MaintTask; onClose: () => void }) {
  const { db, household, modules } = useHousehold();
  const { session } = useAuth();
  const api = useApi();
  const sync = useSync();
  const online = useOnline();
  const today = todayISO();
  const me = session?.user.id ?? null;
  const [form, setForm] = useState<DoneForm>(() => newDoneForm(today, me));
  const [phase, setPhase] = useState<Phase>({ name: 'new' });
  const [touched, setTouched] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const contractors = useLiveQuery(async () => (db && household ? liveContractors(await db.contractor.where('household_id').equals(household.id).toArray()) : []), [db, household?.id]);
  const problem = validateDone(form);
  const set = (k: keyof DoneForm) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const others = (household ? (readMembersCache(household.id) ?? []) : []).filter((r) => r.member.user_id !== me);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (Object.keys(problem).length > 0 || phase.name !== 'new' || !db || !household) return;
    setPhase({ name: 'saving' });
    setError(null);
    try {
      const outcome = await markDone({ db, api, online: () => navigator.onLine, mutate: { onQueued: () => void sync.kick() } }, { householdId: household.id, task, form });
      if (outcome.status === 'error') {
        setError(ERRORS[outcome.code]);
        setPhase({ name: 'new' });
      } else {
        setPhase({ name: 'done', outcome });
      }
    } catch {
      setError(ERRORS.unknown);
      setPhase({ name: 'new' });
    }
  }

  if (phase.name === 'done' && household) {
    const { outcome } = phase;
    return (
      <Sheet title="Done" onClose={onClose}>
        <div className={styles.form} data-testid="mark-done-saved">
          <p role="status" data-testid={outcome.status === 'queued' ? 'offline-queued' : 'saved'}>{outcome.status === 'queued' ? 'Saved on this device. It will sync when you are online.' : 'Saved.'}</p>
          {outcome.nextDue && task.rrule ? <p data-testid="next-due">Next due: {shortDay(outcome.nextDue, today)}</p> : null}
          <section className={styles.section} aria-label="Photos">
            <h3 className={styles.sectionHead}>Photos</h3>
            <AttachmentPicker householdId={household.id} entity="maint_log" entityId={outcome.logId} enabled={modules.maintenance} photoOnly />
          </section>
          <button type="button" className={styles.primary} onClick={onClose}>
            Close
          </button>
        </div>
      </Sheet>
    );
  }

  const saving = phase.name === 'saving';
  return (
    <Sheet title="Mark done" onClose={onClose}>
      <form id="mark-done" className={styles.form} onSubmit={(e) => void submit(e)}>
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
            <option value="">Nobody</option>
          </select>
        </label>
        <label className={styles.field}>
          Contractor
          <select value={form.contractorId} onChange={set('contractorId')}>
            <option value="">None</option>
            {(contractors ?? []).map((c) => (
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
        {!online ? <p data-testid="offline-hint">You are offline. This will be saved on this device and synced later.</p> : null}
        {error ? <p role="alert">{error}</p> : null}
        <p aria-live="polite" data-testid="saving">
          {saving ? 'Saving…' : ''}
        </p>
        <button type="submit" className={styles.primary} disabled={saving}>
          Save
        </button>
      </form>
    </Sheet>
  );
}
