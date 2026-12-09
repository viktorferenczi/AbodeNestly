import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import type { PantryItem } from '@abodenestly/contract';
import { Link, useSearchParams } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { SEARCH_DEBOUNCE_MS } from '../core/Search.tsx';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { SearchField } from '../ui/SearchField.tsx';
import { UndoToast } from '../ui/UndoToast.tsx';
import { useDebounced } from '../ui/useDebounced.ts';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { addOne, addScanned, createItem, expiryCaption, expiryState, itemRows, quantityLabel, todayISO, updateItem, consumeOne } from './Items.ts';
import { filterItems } from './PantryFilter.ts';
import { locationRows } from './Locations.ts';
import { PantryItemSheet } from './PantryItemSheet.tsx';
import { PantryQuantityStepper } from './PantryQuantityStepper.tsx';
import { BarcodeScanner } from '../core/barcode/BarcodeScanner.tsx';
import { useDrainLookups } from '../core/barcode/useDrainLookups.ts';
import { useDeferredFinish } from './useDeferredFinish.ts';
import styles from './Pantry.module.css';

// DESIGN D1: location segment, search (PANT-06) and the items. Category grouping waits for PANT-08.
export function PantryOverview() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;
  const [params, setParams] = useSearchParams();
  const radios = useRef<(HTMLButtonElement | null)[]>([]);
  const sync = useSync();
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [scanning, setScanning] = useState(false);
  const [sheet, setSheet] = useState<{ mode: 'new' } | { mode: 'edit'; item: PantryItem } | null>(null);
  // One row's stepper is open at a time (DESIGN D1).
  const [openId, setOpenId] = useState<string | null>(null);
  // The typed text starts from ?q= so a reload keeps the search; the debounced copy filters and is mirrored back to ?q=.
  const [text, setText] = useState(() => params.get('q') ?? '');
  const debounced = useDebounced(text, SEARCH_DEBOUNCE_MS);
  // Clearing applies at once; typing waits for the debounce.
  const query = text === '' ? '' : debounced.trim();

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [locations, categories, items, conversions] = await Promise.all([
      db.location.where('household_id').equals(householdId).toArray(),
      db.category.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
      db.unit_conversion.where('household_id').equals(householdId).toArray(),
    ]);
    return { locations, categories, items, conversions };
  }, [db, householdId]);

  const rows = useMemo(() => (data ? locationRows(data.locations, data.items) : null), [data]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  // A delete is written after the undo window; leaving the screen writes what is still waiting.
  const { pending, defer: deferFinish, undo } = useDeferredFinish(db, deps);
  // PANT-09: queued barcode lookups also fix up pantry items.
  useDrainLookups(db, householdId, deps);

  useEffect(() => {
    if (!openId) return;
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (e.key === 'Escape') setOpenId(null);
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [openId]);

  // The row as it was when the sheet opened: a pull while the sheet is open must not change the diff `updateItem` writes.
  const editing = sheet?.mode === 'edit' ? sheet.item : null;
  // The row was deleted elsewhere while its sheet was open: drop the sheet.
  const gone = editing != null && data != null && !data.items.some((i) => i.id === editing.id && i.deleted_at == null);
  useEffect(() => {
    if (gone) setSheet(null);
  }, [gone]);

  // PANT-16: a tapped eat-soon push or inbox row arrives as `?item=<id>`; open that item once, then drop the parameter.
  const asked_item = params.get('item');
  const target = asked_item && data ? data.items.find((i) => i.id === asked_item && i.deleted_at == null) : undefined;
  useEffect(() => {
    if (!asked_item || !data) return;
    if (target) setSheet({ mode: 'edit', item: target });
    setParams(
      (cur) => {
        const out = new URLSearchParams(cur);
        out.delete('item');
        return out;
      },
      { replace: true },
    );
  }, [asked_item, data, target, setParams]);

  useEffect(() => {
    const next = text === '' ? '' : debounced.trim();
    if (next === (params.get('q') ?? '')) return;
    setParams(
      (cur) => {
        const out = new URLSearchParams(cur);
        if (next) out.set('q', next);
        else out.delete('q');
        return out;
      },
      { replace: true },
    );
  }, [text, debounced, params, setParams]);

  const visible = useMemo(() => {
    if (!data) return null;
    const hidden = new Set(pending.map((p) => p.id));
    return data.items.filter((i) => !hidden.has(i.id));
  }, [data, pending]);

  if (status !== 'ready' || !modules.pantry || !rows || !data || !visible || !db || !householdId) return null;

  // An id that no longer names a live location (deleted elsewhere, or a stale link) falls back to All.
  const asked = params.get('location');
  const selected = rows.some((r) => r.id === asked) ? asked : null;
  const groups = itemRows(filterItems(visible, query), data.locations, selected);
  const hasItems = visible.some((i) => i.deleted_at == null);
  const today = todayISO();
  const selectedName = rows.find((r) => r.id === selected)?.name;

  const defer = (entry: { id: string; name: string }) => deferFinish({ ...entry, reason: 'discarded' });
  const toggle = (id: string) => setOpenId((cur) => (cur === id ? null : id));
  const pick = (id: string | null) =>
    setParams(
      (cur) => {
        const out = new URLSearchParams(cur);
        if (id) out.set('location', id);
        else out.delete('location');
        return out;
      },
      { replace: true },
    );
  const segments = [{ id: null as string | null, name: 'All' }, ...rows];

  // WAI-ARIA radio group: roving tabindex, arrows move and select, Home/End jump to the ends.
  const onSegmentKey = (e: KeyboardEvent, index: number) => {
    const last = segments.length - 1;
    const next = {
      ArrowRight: index === last ? 0 : index + 1,
      ArrowDown: index === last ? 0 : index + 1,
      ArrowLeft: index === 0 ? last : index - 1,
      ArrowUp: index === 0 ? last : index - 1,
      Home: 0,
      End: last,
    }[e.key];
    if (next === undefined) return;
    e.preventDefault();
    pick(segments[next]!.id);
    radios.current[next]?.focus();
  };

  return (
    <div className={styles.pantry} data-testid="pantry">
      <div className={styles.head}>
        <h2 className={styles.heading}>Pantry</h2>
        <div className={styles.headActions}>
          <Link to="/pantry/eat-soon" className={styles.link}>
            Eat soon
          </Link>
          <Link to="/pantry/recipes" className={styles.link}>
            Recipes
          </Link>
          <Link to="/pantry/usage" className={styles.link}>
            Usage
          </Link>
          <Link to="/pantry/settings" className={styles.link}>
            Settings
          </Link>
          <button type="button" className={styles.plus} aria-label="Scan barcode" onClick={() => setScanning(true)}>
            <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round">
              <path d="M4 7v10M7 7v10M11 7v10M14 7v10M18 7v10M20 7v10" />
            </svg>
          </button>
          <button type="button" className={styles.plus} aria-label="Add item" onClick={() => setSheet({ mode: 'new' })}>
            +
          </button>
        </div>
      </div>
      <div role="radiogroup" aria-label="Location" className={styles.segments}>
        {segments.map((s, index) => (
          <button
            key={s.id ?? 'all'}
            ref={(el) => {
              radios.current[index] = el;
            }}
            type="button"
            role="radio"
            aria-checked={s.id === selected}
            tabIndex={s.id === selected ? 0 : -1}
            className={styles.segment}
            onClick={() => pick(s.id)}
            onKeyDown={(e) => onSegmentKey(e, index)}
          >
            {s.name}
          </button>
        ))}
      </div>
      {hasItems ? <SearchField value={text} onChange={setText} label="Search pantry" placeholder="Search pantry" /> : null}
      {!hasItems ? (
        <EmptyState title="Add what's in your fridge" text="Keep track of what you have at home, and what is about to run out." />
      ) : groups.length === 0 || groups.every((g) => g.items.length === 0) ? (
        query ? (
          <EmptyState title={`No items match "${query}"`} text="Try another name or place." />
        ) : (
          <EmptyState title={`Nothing in ${selectedName ?? 'this place'} yet`} text="Add an item here, or pick another place." />
        )
      ) : (
        groups.map((g) => (
          <section key={g.id ?? 'none'} className={styles.section} aria-label={g.name}>
            {selected === null ? <h3 className={styles.subheading}>{g.name}</h3> : null}
            <ul className={styles.rows} aria-label={g.name}>
              {g.items.map((i) => {
                const state = expiryState(i.expires_at, today);
                return (
                  <ListRow
                    key={i.id}
                    title={i.name}
                    trailing={openId === i.id ? undefined : quantityLabel(Math.max(0, i.quantity), i.unit)}
                    caption={expiryCaption(i.expires_at, today) ?? undefined}
                    captionTone={state === 'expired' ? 'danger' : state === 'soon' ? 'warn' : undefined}
                    onOpen={() => setSheet({ mode: 'edit', item: i })}
                    onSwipeLeft={() => defer({ id: i.id, name: i.name })}
                    onSwipeRight={() => toggle(i.id)}
                    actions={
                      <>
                        {openId === i.id ? (
                          <PantryQuantityStepper
                            name={i.name}
                            quantity={i.quantity}
                            unit={i.unit}
                            onMinus={() => void consumeOne(db, deps, i.id).catch(() => undefined)}
                            onPlus={() => void addOne(db, deps, i.id).catch(() => undefined)}
                          />
                        ) : null}
                        <button type="button" aria-label={`Adjust quantity of ${i.name}`} aria-expanded={openId === i.id} onClick={() => toggle(i.id)}>
                          Adjust
                        </button>
                        <button type="button" aria-label={`Delete ${i.name}`} onClick={() => defer({ id: i.id, name: i.name })}>
                          Delete
                        </button>
                      </>
                    }
                  />
                );
              })}
            </ul>
          </section>
        ))
      )}
      {pending.map((p, index) => (
        <UndoToast key={p.id} index={pending.length - 1 - index} message={`Deleted ${p.name}`} onUndo={() => undo(p.id)} />
      ))}
      {sheet && (sheet.mode === 'new' || (editing && !gone)) ? (
        <PantryItemSheet
          item={editing}
          locations={data.locations}
          categories={data.categories}
          conversions={data.conversions}
          defaultLocationId={selected ?? rows[0]?.id ?? ''}
          today={today}
          shoppingOn={modules.shopping}
          onClose={() => setSheet(null)}
          onDelete={
            editing
              ? () => {
                  defer({ id: editing.id, name: editing.name });
                  setSheet(null);
                }
              : undefined
          }
          onSave={async (fields) => {
            if (editing) await updateItem(db, deps, editing, fields);
            else await createItem(db, deps, { householdId, fields });
            setSheet(null);
          }}
        />
      ) : null}
      {scanning ? (
        <BarcodeScanner
          householdId={householdId}
          table="pantry_item"
          add={(row) => addScanned(db, deps, { householdId, locationId: selected ?? rows[0]?.id ?? null }, row)}
          onClose={() => setScanning(false)}
        />
      ) : null}
    </div>
  );
}
