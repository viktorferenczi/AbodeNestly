import { useMemo, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import type { House as HouseRow } from '@abodenestly/contract';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { ListRow } from '../ui/ListRow.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { emptyForm, formOf, liveHouses, saveHouse, validateHouse, type HouseForm } from './House.ts';
import styles from './House.module.css';

function Form({ initial, onSave, id }: { initial: HouseForm; onSave: (f: HouseForm) => Promise<void>; id: string }) {
  const [form, setForm] = useState(initial);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const problem = validateHouse(form);
  const set = (k: keyof HouseForm) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (problem.name || problem.buildYear || busy) return;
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
      {touched && problem.name ? <p role="alert">Give the house a name</p> : null}
      <label className={styles.field}>
        Address
        <input value={form.address} onChange={set('address')} autoComplete="off" />
      </label>
      <label className={styles.field}>
        Build year
        <input value={form.buildYear} onChange={set('buildYear')} inputMode="numeric" autoComplete="off" aria-invalid={touched && problem.buildYear != null} />
      </label>
      {touched && problem.buildYear ? <p role="alert">Use a four-digit year</p> : null}
      <label className={styles.field}>
        Notes
        <textarea value={form.notes} onChange={set('notes')} rows={4} />
      </label>
      {failed ? <p role="alert">Could not save the house. Try again.</p> : null}
      <button type="submit" className={styles.primary} disabled={busy}>
        Save
      </button>
    </form>
  );
}

// DESIGN E12. Reads only the local database and writes through the outbox, so it all works offline.
export function House() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [sheet, setSheet] = useState<{ house: HouseRow | null } | null>(null);
  const rows = useLiveQuery(async () => (db && householdId ? liveHouses(await db.house.where('household_id').equals(householdId).toArray()) : null), [db, householdId]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || !rows || !db || !householdId) return null;

  const save = (id: string | undefined) => async (form: HouseForm) => {
    await saveHouse(db, deps, { householdId, id, form });
    setSheet(null);
  };

  return (
    <div className={styles.house} data-testid="house">
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>House</h2>
        {rows.length > 0 ? (
          <button type="button" className={styles.plus} aria-label="New house" onClick={() => setSheet({ house: null })}>
            +
          </button>
        ) : null}
      </div>
      {rows.length === 0 ? (
        <Form key="first" id="house-first" initial={emptyForm} onSave={save(undefined)} />
      ) : (
        <ul className={styles.rows} aria-label="Houses">
          {rows.map((h) => (
            <ListRow
              key={h.id}
              title={h.name}
              subtitle={[h.address, h.build_year == null ? null : `built ${h.build_year}`].filter(Boolean).join(' · ') || undefined}
              onOpen={() => setSheet({ house: h })}
            />
          ))}
        </ul>
      )}
      {sheet ? (
        <Sheet title={sheet.house ? 'Edit house' : 'New house'} onClose={() => setSheet(null)}>
          <Form key={sheet.house?.id ?? 'new'} id="house-sheet" initial={sheet.house ? formOf(sheet.house) : emptyForm} onSave={save(sheet.house?.id)} />
        </Sheet>
      ) : null}
    </div>
  );
}
