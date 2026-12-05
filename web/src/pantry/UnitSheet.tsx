import { useId, useState, type FormEvent } from 'react';
import { Sheet } from '../ui/Sheet.tsx';
import { formatFactor, parseFactor, validateConversion } from './Units.ts';
import styles from './Pantry.module.css';

type Props = {
  /** Set to change the factor of an existing pair: the units are then fixed, as they are the row's key. */
  editing?: { from: string; to: string; factor: number };
  /** Offline the sheet says so and Save stays off: the table is written straight to the server (SPEC §7). */
  online: boolean;
  onSave: (input: { from: string; to: string; factor: number }) => Promise<boolean>;
  onClose: () => void;
};

// DESIGN D4 sheet: "1 [from] = [factor] [to]".
export function UnitSheet({ editing, online, onSave, onClose }: Props) {
  const [from, setFrom] = useState(editing?.from ?? '');
  const [to, setTo] = useState(editing?.to ?? '');
  const [factor, setFactor] = useState(editing ? formatFactor(editing.factor) : '');
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const [dirty, setDirty] = useState(false);
  const errorId = useId();
  const parsed = parseFactor(factor);
  const problem = validateConversion(from, to, parsed);
  const message =
    problem === 'same'
      ? 'Choose two different units'
      : dirty && problem === 'from'
        ? 'Enter a unit'
        : dirty && problem === 'to'
          ? 'Enter a unit to convert to'
          : dirty && problem === 'factor'
            ? 'Enter a number above 0'
            : null;

  async function submit(e?: FormEvent) {
    e?.preventDefault();
    setDirty(true);
    if (problem || typeof parsed !== 'number' || busy || !online) return;
    setBusy(true);
    setFailed(false);
    try {
      const ok = await onSave({ from: from.trim(), to: to.trim(), factor: parsed });
      if (!ok) setFailed(true);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Sheet
      title={editing ? 'Edit conversion' : 'New conversion'}
      onClose={onClose}
      footer={
        <div className={styles.footer}>
          <button type="button" className={styles.primary} disabled={busy || !online || problem != null} onClick={() => void submit()}>
            Save
          </button>
        </div>
      }
    >
      <form className={styles.form} onSubmit={(e) => void submit(e)}>
        {!online ? <p role="status">Needs a connection to add a conversion</p> : null}
        <label className={styles.field}>
          From unit (1 of)
          <input
            value={from}
            onChange={(e) => {
              setFrom(e.target.value);
              setDirty(true);
            }}
            autoComplete="off"
            placeholder="kg"
            readOnly={editing != null}
            aria-describedby={message && (problem === 'from' || problem === 'same') ? errorId : undefined}
          />
        </label>
        <label className={styles.field}>
          Equals
          <input
            value={factor}
            onChange={(e) => {
              setFactor(e.target.value);
              setDirty(true);
            }}
            inputMode="decimal"
            autoComplete="off"
            placeholder="1000"
            aria-invalid={problem === 'factor' && dirty}
            aria-describedby={message && problem === 'factor' ? errorId : undefined}
          />
        </label>
        <label className={styles.field}>
          To unit
          <input
            value={to}
            onChange={(e) => {
              setTo(e.target.value);
              setDirty(true);
            }}
            autoComplete="off"
            placeholder="g"
            readOnly={editing != null}
            aria-describedby={message && (problem === 'to' || problem === 'same') ? errorId : undefined}
          />
        </label>
        {message ? (
          <p id={errorId} role="alert" className={styles.error}>
            {message}
          </p>
        ) : null}
        {failed ? <p role="alert">Could not save the conversion. Try again.</p> : null}
        <button type="submit" hidden />
      </form>
    </Sheet>
  );
}
