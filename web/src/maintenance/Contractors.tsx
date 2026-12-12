import { useMemo, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import type { Contractor } from '@abodenestly/contract';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { contractorFormOf, emptyContractorForm, liveContractors, mailHref, saveContractor, telHref, validateContractor, type ContractorForm } from './Contractors.ts';
import styles from './Contractors.module.css';

function Form({ id, initial, onSave }: { id: string; initial: ContractorForm; onSave: (f: ContractorForm) => Promise<void> }) {
  const [form, setForm] = useState(initial);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const problem = validateContractor(form);
  const set = (k: keyof ContractorForm) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (problem.name || problem.email || busy) return;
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
        Name
        <input value={form.name} onChange={set('name')} autoComplete="off" aria-invalid={touched && problem.name != null} />
      </label>
      {touched && problem.name ? <p role="alert">Give the contractor a name</p> : null}
      <label className={styles.field}>
        Trade
        <input value={form.trade} onChange={set('trade')} autoComplete="off" />
      </label>
      <label className={styles.field}>
        Phone
        <input value={form.phone} onChange={set('phone')} type="tel" autoComplete="off" />
      </label>
      <label className={styles.field}>
        Email
        <input value={form.email} onChange={set('email')} type="email" autoComplete="off" aria-invalid={touched && problem.email != null} />
      </label>
      {touched && problem.email ? <p role="alert">Use an email like name@example.com</p> : null}
      <label className={styles.field}>
        Notes
        <textarea value={form.notes} onChange={set('notes')} rows={3} />
      </label>
      {failed ? <p role="alert">Could not save the contractor. Try again.</p> : null}
      <button type="submit" className={styles.primary} disabled={busy}>
        Save
      </button>
    </form>
  );
}

// A value the device cannot act on (a phone with no digits, a malformed email) stays plain text.
const Contact = ({ href, text }: { href: string | null; text: string }) => (href ? <a href={href}>{text}</a> : <span>{text}</span>);

// DESIGN E13. Local reads and outbox writes, so it all works offline. Tapping a phone or email hands over to the device.
export function Contractors() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [sheet, setSheet] = useState<{ contractor: Contractor | null } | null>(null);
  const rows = useLiveQuery(async () => (db && householdId ? liveContractors(await db.contractor.where('household_id').equals(householdId).toArray()) : null), [db, householdId]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || !rows || !db || !householdId) return null;

  const save = (id: string | undefined) => async (form: ContractorForm) => {
    await saveContractor(db, deps, { householdId, id, form });
    setSheet(null);
  };

  return (
    <div className={styles.house} data-testid="contractors">
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Contractors</h2>
        <button type="button" className={styles.plus} aria-label="New contractor" onClick={() => setSheet({ contractor: null })}>
          +
        </button>
      </div>
      {rows.length === 0 ? (
        <EmptyState
          title="No contractors yet"
          text="Keep the plumber, the electrician and the rest where you can call them in one tap."
          action={
            <button type="button" className={styles.primary} onClick={() => setSheet({ contractor: null })}>
              Add a contractor
            </button>
          }
        />
      ) : (
        <ul className={styles.rows} aria-label="Contractors">
          {rows.map((c) => (
            <ListRow
              key={c.id}
              title={c.name}
              chip={c.trade ?? undefined}
              subtitle={c.notes ?? undefined}
              onOpen={() => setSheet({ contractor: c })}
              actions={
                c.phone || c.email ? (
                  <span className={styles.contact}>
                    {c.phone ? <Contact href={telHref(c.phone)} text={c.phone} /> : null}
                    {c.email ? <Contact href={mailHref(c.email)} text={c.email} /> : null}
                  </span>
                ) : undefined
              }
            />
          ))}
        </ul>
      )}
      {sheet ? (
        <Sheet title={sheet.contractor ? 'Edit contractor' : 'New contractor'} onClose={() => setSheet(null)}>
          <Form key={sheet.contractor?.id ?? 'new'} id="contractor-sheet" initial={sheet.contractor ? contractorFormOf(sheet.contractor) : emptyContractorForm} onSave={save(sheet.contractor?.id)} />
        </Sheet>
      ) : null}
    </div>
  );
}
