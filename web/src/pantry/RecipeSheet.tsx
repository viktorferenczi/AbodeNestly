import { useState, type FormEvent } from 'react';
import { Sheet } from '../ui/Sheet.tsx';
import styles from './Pantry.module.css';

type Props = {
  title: string;
  initial: { name: string; instructions: string; lines: string };
  onSave: (input: { name: string; instructions: string; lines: string }) => Promise<void>;
  onClose: () => void;
};

// DESIGN D7 `edit` (and D6's "+"): name, one ingredient per line ("2 kg flour"), instructions.
export function RecipeSheet({ title, initial, onSave, onClose }: Props) {
  const [name, setName] = useState(initial.name);
  const [lines, setLines] = useState(initial.lines);
  const [instructions, setInstructions] = useState(initial.instructions);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const blank = name.trim() === '';

  async function submit(e?: FormEvent) {
    e?.preventDefault();
    if (blank || busy) return;
    setBusy(true);
    setFailed(false);
    try {
      await onSave({ name, instructions, lines });
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Sheet
      title={title}
      onClose={onClose}
      footer={
        <button type="button" className={styles.primary} disabled={busy || blank} onClick={() => void submit()}>
          Save
        </button>
      }
    >
      <form className={styles.form} onSubmit={(e) => void submit(e)}>
        <label className={styles.field}>
          Name
          <input value={name} onChange={(e) => setName(e.target.value)} autoComplete="off" />
        </label>
        <label className={styles.field}>
          Ingredients
          <textarea value={lines} onChange={(e) => setLines(e.target.value)} rows={6} placeholder={'2 kg flour\n3 eggs\nsalt'} />
        </label>
        <label className={styles.field}>
          Instructions
          <textarea value={instructions} onChange={(e) => setInstructions(e.target.value)} rows={5} />
        </label>
        {failed ? <p role="alert">Could not save the recipe. Try again.</p> : null}
      </form>
    </Sheet>
  );
}
