import { useState, type FormEvent } from 'react';
import type { Location, LocationKind } from '@abodenestly/contract';
import { Sheet } from '../ui/Sheet.tsx';
import { KIND_LABEL, validateLocationName } from './Locations.ts';
import styles from './Pantry.module.css';

type Props = {
  locations: Location[];
  /** Set to rename; the kind of an existing place is not editable. */
  editing?: { id: string; name: string };
  onSave: (input: { name: string; kind: LocationKind }) => Promise<void>;
  onClose: () => void;
};

// DESIGN D4 sheet: Name, plus Kind for a new location.
export function LocationSheet({ locations, editing, onSave, onClose }: Props) {
  const [name, setName] = useState(editing?.name ?? '');
  const [kind, setKind] = useState<LocationKind>('other');
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const [dirty, setDirty] = useState(false);
  const problem = validateLocationName(name, locations, editing?.id);

  async function submit(e?: FormEvent) {
    e?.preventDefault();
    if (problem) setDirty(true);
    if (problem || busy) return;
    setBusy(true);
    setFailed(false);
    try {
      await onSave({ name: name.trim(), kind });
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  }

  const message = problem === 'duplicate' ? `You already have a location called ${name.trim()}` : problem === 'empty' && dirty ? 'Enter a name' : null;

  return (
    <Sheet
      title={editing ? 'Rename location' : 'New location'}
      onClose={onClose}
      footer={
        <button type="button" className={styles.primary} disabled={busy || problem != null} onClick={() => void submit()}>
          Save
        </button>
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
          />
        </label>
        {!editing ? (
          <label className={styles.field}>
            Kind
            <select value={kind} onChange={(e) => setKind(e.target.value as LocationKind)}>
              {(Object.keys(KIND_LABEL) as LocationKind[]).map((k) => (
                <option key={k} value={k}>
                  {KIND_LABEL[k]}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {message ? <p role="alert">{message}</p> : null}
        {failed ? <p role="alert">Could not save the location. Try again.</p> : null}
      </form>
    </Sheet>
  );
}
