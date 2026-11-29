import { useId, useState, type FormEvent } from 'react';
import type { Location, PantryItem } from '@abodenestly/contract';
import { Stepper } from '../ui/Stepper.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { expiryState, formFrom, isLow, parseThreshold, quantityLabel, toFields, validateItem, type ItemFields } from './Items.ts';
import { locationRows } from './Locations.ts';
import { ItemHistory } from './ItemHistory.tsx';
import styles from './Pantry.module.css';

type Props = {
  /** The item being edited, or null for a new one. */
  item: PantryItem | null;
  locations: Location[];
  /** Where a new item starts: the segment's place, or the first default under All. */
  defaultLocationId: string;
  today: string;
  /** Shopping module on: the auto-add switch shows. Off, it is hidden and the stored value is left alone. */
  shoppingOn: boolean;
  onSave: (fields: ItemFields) => Promise<void>;
  /** Edit only: closes the sheet and starts the undo toast. */
  onDelete?: () => void;
  onClose: () => void;
};

// DESIGN D2, PANT-02 and PANT-04 parts: name, unit, location, added, expiry, note, low-stock threshold and auto-add. Quantity is read-only text until PANT-03's stepper.
export function PantryItemSheet({ item, locations, defaultLocationId, today, shoppingOn, onSave, onDelete, onClose }: Props) {
  const [form, setForm] = useState(() => formFrom(item, { locationId: defaultLocationId, today }));
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const [dirty, setDirty] = useState(false);
  const set = (patch: Partial<typeof form>) => {
    setForm((f) => ({ ...f, ...patch }));
    setDirty(true);
  };
  const problem = validateItem(form.name);
  const badThreshold = !parseThreshold(form.lowThreshold).ok;
  const thresholdErrorId = useId();
  const thresholdHintId = useId();
  const switchHintId = useId();
  const noThreshold = form.lowThreshold.trim() === '';
  // Low is judged on the stored row, not on the unsaved form.
  const low = item != null && isLow(item);
  const expired = expiryState(form.expiresAt || null, today) === 'expired';
  // A place that was deleted elsewhere is not offered; the item then reads "No location".
  const choices = locationRows(locations, []);
  const selected = choices.some((l) => l.id === form.locationId) ? form.locationId : '';

  async function submit(e?: FormEvent) {
    e?.preventDefault();
    if (problem) setDirty(true);
    const fields = toFields({ ...form, locationId: selected }, today);
    if (!fields || busy) return;
    setBusy(true);
    setFailed(false);
    try {
      await onSave(fields);
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Sheet
      title={item ? 'Edit item' : 'New item'}
      onClose={onClose}
      footer={
        <div className={styles.footer}>
          {item && onDelete ? (
            <button type="button" className={styles.delete} onClick={onDelete}>
              Delete
            </button>
          ) : null}
          <button type="button" className={styles.primary} disabled={busy || problem != null || badThreshold} onClick={() => void submit()}>
            Save
          </button>
        </div>
      }
    >
      <form className={styles.form} onSubmit={(e) => void submit(e)}>
        {expired ? (
          <p role="status" className={styles.expired}>
            Expired
          </p>
        ) : null}
        {low ? (
          <p role="status" className={styles.low}>
            {shoppingOn && item?.auto_add ? 'Below threshold — on the Groceries list' : 'Below threshold'}
          </p>
        ) : null}
        <label className={styles.field}>
          Name
          <input value={form.name} onChange={(e) => set({ name: e.target.value })} autoComplete="off" aria-invalid={problem != null && dirty} />
        </label>
        {problem && dirty ? <p role="alert">Enter a name</p> : null}
        <div className={styles.field}>
          <span>Quantity</span>
          <span data-testid="quantity">{quantityLabel(item?.quantity ?? 1, form.unit.trim() || null)}</span>
        </div>
        <label className={styles.field}>
          Unit
          <input value={form.unit} onChange={(e) => set({ unit: e.target.value })} autoComplete="off" />
        </label>
        <label className={styles.field}>
          Location
          <select value={selected} onChange={(e) => set({ locationId: e.target.value })}>
            {choices.map((l) => (
              <option key={l.id} value={l.id}>
                {l.name}
              </option>
            ))}
            <option value="">No location</option>
          </select>
        </label>
        <label className={styles.field}>
          Added
          <input type="date" value={form.addedAt} onChange={(e) => set({ addedAt: e.target.value })} />
        </label>
        <label className={styles.field}>
          Expires
          <input type="date" value={form.expiresAt} onChange={(e) => set({ expiresAt: e.target.value })} />
        </label>
        <div className={styles.field}>
          <span>Low stock threshold</span>
          <Stepper
            label="Low stock threshold"
            allowZero
            value={form.lowThreshold}
            onChange={(lowThreshold) => set({ lowThreshold })}
            invalid={badThreshold}
            describedBy={badThreshold ? thresholdErrorId : thresholdHintId}
          />
          {badThreshold ? (
            <p id={thresholdErrorId} role="alert" className={styles.error}>
              Enter a number, or leave it empty
            </p>
          ) : (
            <p id={thresholdHintId} className={styles.hint}>
              Leave empty to never add it automatically
            </p>
          )}
        </div>
        {shoppingOn ? (
          <>
            <label className={styles.switchRow}>
              <input
                type="checkbox"
                role="switch"
                checked={form.autoAdd}
                aria-describedby={noThreshold ? switchHintId : undefined}
                onChange={(e) => set({ autoAdd: e.target.checked })}
              />
              Add to shopping list automatically
            </label>
            {noThreshold ? (
              <p id={switchHintId} className={styles.hint}>
                Set a threshold to use this
              </p>
            ) : null}
          </>
        ) : null}
        <label className={styles.field}>
          Note
          <textarea rows={3} value={form.note} onChange={(e) => set({ note: e.target.value })} />
        </label>
        {item ? <ItemHistory itemId={item.id} unit={item.unit} /> : null}
        {/* Enter in a single-line field submits; the visible Save lives in the footer. */}
        <button type="submit" hidden />
        {failed ? <p role="alert">Could not save the item. Try again.</p> : null}
      </form>
    </Sheet>
  );
}
