import { useId, useState, type FormEvent } from 'react';
import type { Category, Location, PantryItem, UnitConversion } from '@abodenestly/contract';
import { Stepper } from '../ui/Stepper.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { expiryState, formFrom, isLow, parseThreshold, quantityLabel, toFields, validateItem, type ItemFields } from './Items.ts';
import { categoryRows, suggestExpiry } from './Categories.ts';
import { locationRows } from './Locations.ts';
import { convertedFigures, figureLabel } from './Units.ts';
import { ItemHistory } from './ItemHistory.tsx';
import { AttachmentPicker } from '../core/AttachmentPicker.tsx';
import styles from './Pantry.module.css';

type Props = {
  /** The item being edited, or null for a new one. */
  item: PantryItem | null;
  locations: Location[];
  categories: Category[];
  /** PANT-13: the household's conversions; a matching one shows the quantity in the other unit beside the stored one. */
  conversions: UnitConversion[];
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

// DESIGN D2, PANT-02, PANT-04 and PANT-08 parts: name, unit, location, category, added, expiry with Suggest, note, low-stock threshold and auto-add. Quantity is read-only text until PANT-03's stepper.
export function PantryItemSheet({ item, locations, categories, conversions, defaultLocationId, today, shoppingOn, onSave, onDelete, onClose }: Props) {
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
  const suggestHintId = useId();
  const thresholdHintId = useId();
  const switchHintId = useId();
  const noThreshold = form.lowThreshold.trim() === '';
  // Low is judged on the stored row, not on the unsaved form.
  const low = item != null && isLow(item);
  const expired = expiryState(form.expiresAt || null, today) === 'expired';
  // A place that was deleted elsewhere is not offered; the item then reads "No location".
  const choices = locationRows(locations, []);
  const selected = choices.some((l) => l.id === form.locationId) ? form.locationId : '';

  // A category deleted elsewhere stays selectable, marked, so an edit never silently clears it.
  const categoryChoices = categoryRows(categories);
  const known = categories.find((c) => c.id === form.categoryId);
  const orphan = form.categoryId !== '' && !categoryChoices.some((c) => c.id === form.categoryId);
  const shelfDays = known?.default_shelf_days ?? null;
  const suggestHint =
    shelfDays == null
      ? orphan
        ? 'This category was deleted'
        : !known
          ? 'Pick a category first'
          : 'This category has no shelf life'
      : `Sets Expires ${shelfDays} ${shelfDays === 1 ? 'day' : 'days'} after Added`;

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
        {/* D2 (PANT-10): the photo comes first. The server signs only for an item it has, so a new item offers it after the first save. */}
        {item ? (
          <AttachmentPicker householdId={item.household_id} entity="pantry_item" entityId={item.id} enabled photoOnly removable />
        ) : (
          <p className={styles.hint} data-testid="photo.hint">
            Save the item to add a photo
          </p>
        )}
        <label className={styles.field}>
          Name
          <input value={form.name} onChange={(e) => set({ name: e.target.value })} autoComplete="off" aria-invalid={problem != null && dirty} />
        </label>
        {problem && dirty ? <p role="alert">Enter a name</p> : null}
        <div className={styles.field}>
          <span>Quantity</span>
          <span data-testid="quantity">{quantityLabel(item?.quantity ?? 1, form.unit.trim() || null)}</span>
          {convertedFigures(item?.quantity ?? 1, form.unit.trim() || null, conversions).map((f) => (
            <span key={f.unit} data-testid="converted">
              {figureLabel(f)}
            </span>
          ))}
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
          Category
          <select value={form.categoryId} onChange={(e) => set({ categoryId: e.target.value })}>
            <option value="">No category</option>
            {categoryChoices.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
            {orphan ? <option value={form.categoryId}>{known ? `${known.name} (deleted)` : '(deleted)'}</option> : null}
          </select>
        </label>
        <label className={styles.field}>
          Added
          <input type="date" value={form.addedAt} onChange={(e) => set({ addedAt: e.target.value })} />
        </label>
        <div className={styles.expiryRow}>
          <label className={styles.field}>
            Expires
            <input type="date" value={form.expiresAt} onChange={(e) => set({ expiresAt: e.target.value })} />
          </label>
          <button
            type="button"
            className={styles.suggest}
            disabled={shelfDays == null}
            aria-describedby={suggestHintId}
            onClick={() => {
              const next = suggestExpiry(form.addedAt || today, shelfDays);
              if (next) set({ expiresAt: next });
            }}
          >
            Suggest
          </button>
        </div>
        <p id={suggestHintId} className={styles.hint}>
          {suggestHint}
        </p>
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
