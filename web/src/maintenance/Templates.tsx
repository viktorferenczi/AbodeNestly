import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import type { Season } from '@abodenestly/contract';
import { useApi } from '../core/api/ApiProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import type { TemplateCacheRow } from '../sync/db.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { useOnline } from '../ui/useOnline.ts';
import { liveHouses } from './House.ts';
import {
  applyChecklist,
  emptyTemplateForm,
  isApplyDisabled,
  loadTemplates,
  parseItems,
  screenState,
  sections,
  SEASONS,
  taskCountText,
  validateTemplate,
  type TemplateForm,
} from './Templates.ts';
import styles from './Templates.module.css';

const label = (season: string | null) => (season ? season[0]!.toUpperCase() + season.slice(1) : undefined);

const APPLY_ERRORS: Record<string, string> = {
  validation: 'The server could not tell where to add the tasks.',
  not_found: 'This checklist no longer exists.',
  forbidden: 'You can not add tasks here.',
  module_disabled: 'Maintenance is turned off for this household.',
  unknown: 'Could not add the tasks. Try again.',
};

function NewTemplateForm({ id, onSave }: { id: string; onSave: (f: TemplateForm) => Promise<boolean> }) {
  const [form, setForm] = useState(emptyTemplateForm);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const problem = validateTemplate(form);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setTouched(true);
    if (problem.name || problem.items || busy) return;
    setBusy(true);
    setFailed(false);
    const ok = await onSave(form);
    setBusy(false);
    setFailed(!ok);
  }

  return (
    <form id={id} className={styles.form} onSubmit={(e) => void submit(e)}>
      <label className={styles.field}>
        Name
        <input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} autoComplete="off" aria-invalid={touched && problem.name != null} />
      </label>
      {touched && problem.name ? <p role="alert">Give the checklist a name</p> : null}
      <label className={styles.field}>
        Season
        <select value={form.season} onChange={(e) => setForm({ ...form, season: e.target.value as Season | '' })}>
          <option value="">Any time</option>
          {SEASONS.map((s) => (
            <option key={s} value={s}>
              {label(s)}
            </option>
          ))}
        </select>
      </label>
      <label className={styles.field}>
        Tasks, one per line
        <textarea value={form.items} onChange={(e) => setForm({ ...form, items: e.target.value })} rows={5} aria-invalid={touched && problem.items != null} />
      </label>
      {touched && problem.items ? <p role="alert">Add at least one task</p> : null}
      {failed ? <p role="alert">Could not save the checklist. You need a connection. Try again.</p> : null}
      <button type="submit" className={styles.primary} disabled={busy}>
        Save
      </button>
    </form>
  );
}

// DESIGN E14. Templates are read online (they are not in the sync list); this household's are cached for an offline preview.
// Apply is an API call, so it needs a network.
export function Templates() {
  const { status, db, household, modules } = useHousehold();
  const api = useApi();
  const sync = useSync();
  const online = useOnline();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [rows, setRows] = useState<TemplateCacheRow[] | null>(null);
  const [version, setVersion] = useState(0);
  const [openId, setOpenId] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [applying, setApplying] = useState(false);
  const [houseId, setHouseId] = useState('');
  const [message, setMessage] = useState<{ kind: 'ok' | 'error'; text: string } | null>(null);
  const houses = useLiveQuery(async () => (db && householdId ? liveHouses(await db.house.where('household_id').equals(householdId).toArray()) : null), [db, householdId]);

  useEffect(() => {
    if (!db || !householdId) return;
    let live = true;
    void loadTemplates(db, api, householdId, online).then((loaded) => {
      if (live) setRows(loaded.rows);
    });
    return () => {
      live = false;
    };
  }, [db, api, householdId, online, version]);

  const groups = useMemo(() => sections(rows ?? []), [rows]);
  if (status !== 'ready' || !modules.maintenance || !rows || !db || !householdId || !houses) return null;

  const open = rows.find((r) => r.id === openId) ?? null;
  const chosenHouse = houses.length === 1 ? houses[0]!.id : houseId;
  const state = applying ? 'applying' : screenState(rows);

  async function apply(template: TemplateCacheRow) {
    if (!db || !householdId) return;
    setApplying(true);
    setMessage(null);
    const outcome = await applyChecklist({ db, api, online: () => navigator.onLine, onApplied: () => void syncRef.current.kick() }, template.id, {
      household_id: householdId,
      ...(chosenHouse ? { house_id: chosenHouse } : {}),
    });
    setApplying(false);
    if (outcome.status === 'applied') {
      setOpenId(null);
      setMessage({ kind: 'ok', text: taskCountText(outcome.tasks.length) });
    } else if (outcome.status === 'offline') {
      setMessage({ kind: 'error', text: 'Adding a checklist needs a connection.' });
    } else {
      setMessage({ kind: 'error', text: APPLY_ERRORS[outcome.code] ?? APPLY_ERRORS.unknown! });
    }
  }

  async function create(form: TemplateForm): Promise<boolean> {
    if (!householdId) return false;
    const res = await api.createTemplate({
      id: crypto.randomUUID(),
      householdId,
      name: form.name.trim(),
      season: form.season || null,
      items: parseItems(form.items).map((title) => ({ id: crypto.randomUUID(), title })),
    });
    if (!res.ok) return false;
    setAdding(false);
    setVersion((v) => v + 1);
    return true;
  }

  const list = (items: TemplateCacheRow[], name: string) => (
    <ul className={styles.rows} aria-label={name}>
      {items.map((t) => (
        <ListRow key={t.id} title={t.name} chip={label(t.season)} subtitle={`${t.items.length} ${t.items.length === 1 ? 'task' : 'tasks'}`} onOpen={() => setOpenId(t.id)} />
      ))}
    </ul>
  );

  return (
    <div className={styles.page} data-testid="templates" data-state={state}>
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Checklists</h2>
        <button type="button" className={styles.plus} aria-label="New checklist" disabled={!online} onClick={() => setAdding(true)}>
          +
        </button>
      </div>
      {message ? (
        <p role={message.kind === 'ok' ? 'status' : 'alert'} className={styles.toast}>
          {message.text}
        </p>
      ) : null}
      {!online ? <p className={styles.note}>You are offline. Seasonal checklists need a connection; your own checklists can still be previewed.</p> : null}
      {groups.global.length > 0 ? (
        <>
          <h3 className={styles.section}>Seasonal</h3>
          {list(groups.global, 'Seasonal checklists')}
        </>
      ) : null}
      <h3 className={styles.section}>Your household</h3>
      {groups.household.length > 0 ? (
        list(groups.household, 'Household checklists')
      ) : (
        <EmptyState
          title="No checklists of your own"
          text="Write down the jobs you repeat each season and add them in one tap."
          action={
            <button type="button" className={styles.primary} disabled={!online} onClick={() => setAdding(true)}>
              Add a checklist
            </button>
          }
        />
      )}
      {open ? (
        <Sheet
          title={open.name}
          onClose={() => setOpenId(null)}
          footer={
            <button type="button" className={styles.primary} disabled={isApplyDisabled(online, applying)} onClick={() => void apply(open)}>
              {applying ? 'Applying…' : 'Apply to house'}
            </button>
          }
        >
          <ul className={styles.items} aria-label="Checklist items">
            {open.items.map((i) => (
              <li key={i.id}>{i.title}</li>
            ))}
          </ul>
          {houses.length > 1 ? (
            <label className={styles.field}>
              House
              <select value={houseId} onChange={(e) => setHouseId(e.target.value)}>
                <option value="">No house</option>
                {houses.map((h) => (
                  <option key={h.id} value={h.id}>
                    {h.name}
                  </option>
                ))}
              </select>
            </label>
          ) : null}
          {!online ? <p role="status">Adding a checklist needs a connection.</p> : null}
        </Sheet>
      ) : null}
      {adding ? (
        <Sheet title="New checklist" onClose={() => setAdding(false)}>
          <NewTemplateForm id="template-sheet" onSave={create} />
        </Sheet>
      ) : null}
    </div>
  );
}
