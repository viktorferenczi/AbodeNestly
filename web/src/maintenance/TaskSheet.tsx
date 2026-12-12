import { useState, type FormEvent } from 'react';
import type { Asset } from '@abodenestly/contract';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { RRulePicker } from './RRulePicker.tsx';
import { validateTask, type TaskForm } from './Tasks.ts';
import styles from './Tasks.module.css';

type Props = { id: string; initial: TaskForm; assets: Asset[]; today: string; onSave: (f: TaskForm) => Promise<void> };

// DESIGN E5: title, asset, RRulePicker with the next due date, assignee (MAINT-15), description.
export function TaskFormFields({ id, initial, assets, today, onSave }: Props) {
  const [form, setForm] = useState(initial);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const { household } = useHousehold();
  const { session } = useAuth();
  const me = session?.user.id ?? null;
  const members = household ? (readMembersCache(household.id) ?? []) : [];
  const others = members.filter((m) => m.member.user_id !== me);
  const problem = validateTask(form);
  const invalid = Object.keys(problem).length > 0;
  const set = (k: keyof TaskForm) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (invalid || busy) return;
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
    <form id={id} className={styles.form} onSubmit={(e) => void submit(e)}>
      <label className={styles.field}>
        Title
        <input value={form.title} onChange={set('title')} autoComplete="off" aria-invalid={touched && problem.title != null} />
      </label>
      {touched && problem.title ? <p role="alert">Give the task a title</p> : null}
      {assets.length > 0 ? (
        <label className={styles.field}>
          Asset
          <select value={form.assetId} onChange={set('assetId')}>
            <option value="">No asset</option>
            {assets.map((a) => (
              <option key={a.id} value={a.id}>
                {a.name}
              </option>
            ))}
          </select>
        </label>
      ) : null}
      <RRulePicker value={form} today={today} onChange={(patch) => setForm((f) => ({ ...f, ...patch }))} />
      {touched && problem.interval ? <p role="alert">Use a whole number from 1 to 999</p> : null}
      <label className={styles.field}>
        {form.preset === 'oneoff' ? 'Due date' : 'Next due'}
        <input type="date" value={form.nextDue} onChange={set('nextDue')} aria-invalid={touched && problem.nextDue != null} />
      </label>
      {touched && problem.nextDue ? <p role="alert">Pick the date it is next due</p> : null}
      <label className={styles.field}>
        Assignee
        <select value={form.assignedTo} onChange={set('assignedTo')}>
          <option value="">Nobody (everyone is reminded)</option>
          {me ? <option value={me}>Me</option> : null}
          {others.map((m) => (
            <option key={m.member.user_id} value={m.member.user_id}>
              {m.profile?.display_name ?? 'Member'}
            </option>
          ))}
          {form.assignedTo && form.assignedTo !== me && !others.some((m) => m.member.user_id === form.assignedTo) ? <option value={form.assignedTo}>Member</option> : null}
        </select>
      </label>
      <label className={styles.field}>
        Description
        <textarea value={form.description} onChange={set('description')} rows={3} />
      </label>
      {failed ? <p role="alert">Could not save the task. Try again.</p> : null}
      <button type="submit" className={styles.primary} disabled={busy}>
        Save
      </button>
    </form>
  );
}
