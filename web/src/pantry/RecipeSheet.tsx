import { useId, useState, type FormEvent } from 'react';
import { Sheet } from '../ui/Sheet.tsx';
import { validateDraft, type ParsedIngredient, type RecipeDraft } from './Recipes.ts';
import styles from './Pantry.module.css';

type Props = {
  /** Set to edit an existing recipe. */
  initial: RecipeDraft;
  editing: boolean;
  onSave: (input: { name: string; instructions: string; ingredients: ParsedIngredient[] }) => Promise<void>;
  onDelete?: () => Promise<void>;
  onClose: () => void;
};

const blankRow = () => ({ name: '', quantity: '', unit: '' });

// DESIGN D7 edit state: the name, the instructions and the ingredient rows (name, optional amount, optional unit).
export function RecipeSheet({ initial, editing, onSave, onDelete, onClose }: Props) {
  const [draft, setDraft] = useState<RecipeDraft>(initial.ingredients.length ? initial : { ...initial, ingredients: [blankRow()] });
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const [dirty, setDirty] = useState(false);
  const errorId = useId();
  const { problem, ingredients } = validateDraft(draft);

  const setRow = (index: number, patch: Partial<RecipeDraft['ingredients'][number]>) =>
    setDraft((d) => ({ ...d, ingredients: d.ingredients.map((r, i) => (i === index ? { ...r, ...patch } : r)) }));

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
    setDirty(true);
    if (problem || busy) return;
    await run(() => onSave({ name: draft.name.trim(), instructions: draft.instructions, ingredients }));
  }

  return (
    <Sheet
      title={editing ? 'Edit recipe' : 'New recipe'}
      onClose={onClose}
      footer={
        <div className={styles.footer}>
          {editing && onDelete ? (
            <button type="button" className={styles.delete} disabled={busy} onClick={() => void run(onDelete)}>
              Delete recipe
            </button>
          ) : null}
          <button type="button" className={styles.primary} disabled={busy || (dirty && problem != null)} onClick={() => void submit()}>
            Save
          </button>
        </div>
      }
    >
      <form className={styles.form} onSubmit={(e) => void submit(e)}>
        <label className={styles.field}>
          Name
          <input
            value={draft.name}
            onChange={(e) => setDraft((d) => ({ ...d, name: e.target.value }))}
            autoComplete="off"
            aria-invalid={dirty && problem?.name != null}
            aria-describedby={dirty && problem?.name ? errorId : undefined}
          />
        </label>
        {dirty && problem?.name ? (
          <p id={errorId} role="alert" className={styles.error}>
            Enter a name
          </p>
        ) : null}
        <label className={styles.field}>
          Instructions
          <textarea value={draft.instructions} onChange={(e) => setDraft((d) => ({ ...d, instructions: e.target.value }))} rows={4} />
        </label>
        <fieldset className={styles.ingredientSet}>
          <legend>Ingredients</legend>
          {draft.ingredients.map((row, index) => {
            const issue = dirty ? problem?.ingredients[index] : undefined;
            const n = index + 1;
            return (
              <div key={row.id ?? `new-${index}`} className={styles.ingredientRow}>
                <label className={styles.field}>
                  <span className={styles.srOnly}>Ingredient {n} name</span>
                  <input
                    placeholder="Name"
                    value={row.name}
                    onChange={(e) => setRow(index, { name: e.target.value })}
                    autoComplete="off"
                    aria-label={`Ingredient ${n} name`}
                    aria-invalid={issue?.name != null}
                  />
                </label>
                <label className={styles.field}>
                  <input
                    placeholder="Amount"
                    value={row.quantity}
                    onChange={(e) => setRow(index, { quantity: e.target.value })}
                    inputMode="decimal"
                    autoComplete="off"
                    aria-label={`Ingredient ${n} amount`}
                    aria-invalid={issue?.quantity != null}
                  />
                </label>
                <label className={styles.field}>
                  <input
                    placeholder="Unit"
                    value={row.unit}
                    onChange={(e) => setRow(index, { unit: e.target.value })}
                    autoComplete="off"
                    aria-label={`Ingredient ${n} unit`}
                  />
                </label>
                <button
                  type="button"
                  className={styles.plus}
                  aria-label={`Remove ingredient ${n}`}
                  onClick={() => setDraft((d) => ({ ...d, ingredients: d.ingredients.filter((_, i) => i !== index) }))}
                >
                  ×
                </button>
                {issue?.name ? (
                  <p role="alert" className={styles.error}>
                    Enter a name for ingredient {n}
                  </p>
                ) : null}
                {issue?.quantity ? (
                  <p role="alert" className={styles.error}>
                    Enter an amount above 0 for ingredient {n}, or leave it empty
                  </p>
                ) : null}
              </div>
            );
          })}
          <button type="button" className={styles.link} onClick={() => setDraft((d) => ({ ...d, ingredients: [...d.ingredients, blankRow()] }))}>
            Add ingredient
          </button>
        </fieldset>
        {failed ? <p role="alert">Could not save the recipe. Try again.</p> : null}
        <button type="submit" hidden />
      </form>
    </Sheet>
  );
}
