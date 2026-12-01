import { useId, useState, type FormEvent } from 'react';
import type { Category } from '@abodenestly/contract';
import { Sheet } from '../ui/Sheet.tsx';
import { parseShelfDays, validateCategoryName } from './Categories.ts';
import styles from './Pantry.module.css';

type Props = {
  categories: Category[];
  /** Set to edit an existing category. */
  editing?: Category;
  onSave: (input: { name: string; shelfDays: number | null }) => Promise<void>;
  onDelete?: () => Promise<void>;
  onClose: () => void;
};

// DESIGN D4 sheet: Name and the optional shelf life in days.
export function CategorySheet({ categories, editing, onSave, onDelete, onClose }: Props) {
  const [name, setName] = useState(editing?.name ?? '');
  const [days, setDays] = useState(editing?.default_shelf_days != null ? String(editing.default_shelf_days) : '');
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const [dirty, setDirty] = useState(false);
  const daysErrorId = useId();
  const nameErrorId = useId();
  const problem = validateCategoryName(name, categories, editing?.id);
  const parsed = parseShelfDays(days);
  const badDays = parsed === 'invalid';

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setFailed(false);
    try {
      await action();
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  }

  async function submit(e?: FormEvent) {
    e?.preventDefault();
    if (problem) setDirty(true);
    if (problem || parsed === 'invalid' || busy) return;
    await run(() => onSave({ name: name.trim(), shelfDays: parsed }));
  }

  const message = problem === 'duplicate' ? `You already have a category called ${name.trim()}` : problem === 'empty' && dirty ? 'Enter a name' : null;

  return (
    <Sheet
      title={editing ? 'Edit category' : 'New category'}
      onClose={onClose}
      footer={
        <div className={styles.footer}>
          {editing && onDelete ? (
            <button type="button" className={styles.delete} disabled={busy} onClick={() => void run(onDelete)}>
              Delete category
            </button>
          ) : null}
          <button type="button" className={styles.primary} disabled={busy || problem != null || badDays} onClick={() => void submit()}>
            Save
          </button>
        </div>
      }
    >
      <form className={styles.form} onSubmit={(e) => void submit(e)}>
        <label className={styles.field}>
          Name
          <input
            value={name}
            onChange={(e) => {
              setName(e.target.value);
              setDirty(true);
            }}
            autoComplete="off"
            aria-invalid={message != null}
            aria-describedby={message ? nameErrorId : undefined}
          />
        </label>
        {message ? (
          <p id={nameErrorId} role="alert" className={styles.error}>
            {message}
          </p>
        ) : null}
        <label className={styles.field}>
          Shelf life (days)
          <input
            value={days}
            onChange={(e) => setDays(e.target.value)}
            inputMode="numeric"
            autoComplete="off"
            aria-invalid={badDays}
            aria-describedby={badDays ? daysErrorId : undefined}
          />
        </label>
        {badDays ? (
          <p id={daysErrorId} role="alert" className={styles.error}>
            Enter whole days from 1 to 3650, or leave it empty
          </p>
        ) : null}
        {failed ? <p role="alert">Could not save the category. Try again.</p> : null}
        {/* Enter in a single-line field submits; the visible Save lives in the footer. */}
        <button type="submit" hidden />
      </form>
    </Sheet>
  );
}
