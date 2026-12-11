import { useState, type FormEvent } from 'react';
import type { House } from '@abodenestly/contract';
import { validateAsset, type AssetForm } from './Assets.ts';
import styles from './Assets.module.css';

type Props = {
  id: string;
  initial: AssetForm;
  houses: House[];
  onSave: (f: AssetForm) => Promise<void>;
};

// DESIGN E11: the asset fields plus the house picker (shown when the household has a house).
export function AssetFormFields({ id, initial, houses, onSave }: Props) {
  const [form, setForm] = useState(initial);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const problem = validateAsset(form);
  const invalid = Object.keys(problem).length > 0;
  const set = (k: keyof AssetForm) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const text = (k: keyof AssetForm, label: string) => (
    <label className={styles.field}>
      {label}
      <input value={form[k]} onChange={set(k)} autoComplete="off" />
    </label>
  );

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
        Name
        <input value={form.name} onChange={set('name')} autoComplete="off" aria-invalid={touched && problem.name != null} />
      </label>
      {touched && problem.name ? <p role="alert">Give the asset a name</p> : null}
      {text('kind', 'Kind')}
      {text('brand', 'Brand')}
      {text('model', 'Model')}
      {text('serial', 'Serial number')}
      {text('room', 'Room')}
      {houses.length > 0 ? (
        <label className={styles.field}>
          House
          <select value={form.houseId} onChange={set('houseId')}>
            <option value="">No house</option>
            {houses.map((h) => (
              <option key={h.id} value={h.id}>
                {h.name}
              </option>
            ))}
          </select>
        </label>
      ) : null}
      <label className={styles.field}>
        Purchase date
        <input type="date" value={form.purchaseDate} onChange={set('purchaseDate')} aria-invalid={touched && problem.purchaseDate != null} />
      </label>
      {touched && problem.purchaseDate ? <p role="alert">Use a valid purchase date</p> : null}
      <label className={styles.field}>
        Purchase price
        <input value={form.purchasePrice} onChange={set('purchasePrice')} inputMode="decimal" autoComplete="off" aria-invalid={touched && problem.purchasePrice != null} />
      </label>
      {touched && problem.purchasePrice ? <p role="alert">Use a price like 249.90</p> : null}
      <label className={styles.field}>
        Warranty until
        <input type="date" value={form.warrantyUntil} onChange={set('warrantyUntil')} aria-invalid={touched && problem.warrantyUntil != null} />
      </label>
      {touched && problem.warrantyUntil ? <p role="alert">Use a valid warranty date</p> : null}
      <label className={styles.field}>
        Notes
        <textarea value={form.notes} onChange={set('notes')} rows={4} />
      </label>
      {failed ? <p role="alert">Could not save the asset. Try again.</p> : null}
      <button type="submit" className={styles.primary} disabled={busy}>
        Save
      </button>
    </form>
  );
}
