import { useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { RecipeSheet } from './RecipeSheet.tsx';
import { createRecipe, progressLabel, recipeRows } from './Recipes.ts';
import styles from './Pantry.module.css';

const SEGMENTS = [
  { id: 'all', name: 'All' },
  { id: 'can', name: 'Can make' },
] as const;

// DESIGN D6: segmented "All / Can make", rows with name and "7 of 9 in stock", "+". Reads only the local database, so it works offline.
export function Recipes() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const sync = useSync();
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const [adding, setAdding] = useState(false);
  const radios = useRef<(HTMLButtonElement | null)[]>([]);
  const canOnly = params.get('show') === 'can';

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [recipes, ingredients, items, conversions] = await Promise.all([
      db.recipe.where('household_id').equals(householdId).toArray(),
      db.recipe_ingredient.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
      db.unit_conversion.where('household_id').equals(householdId).toArray(),
    ]);
    return { recipes, ingredients, items, conversions };
  }, [db, householdId]);

  if (status !== 'ready' || !modules.pantry || !data || !db || !householdId) return null;

  const all = recipeRows(data.recipes, data.ingredients, data.items, data.conversions);
  const shown = canOnly ? all.filter((m) => m.canMake) : all;
  const pick = (id: string) =>
    setParams(
      (cur) => {
        const out = new URLSearchParams(cur);
        if (id === 'can') out.set('show', 'can');
        else out.delete('show');
        return out;
      },
      { replace: true },
    );
  const onKey = (e: KeyboardEvent, index: number) => {
    const next = { ArrowRight: 1 - index, ArrowDown: 1 - index, ArrowLeft: 1 - index, ArrowUp: 1 - index, Home: 0, End: 1 }[e.key];
    if (next === undefined) return;
    e.preventDefault();
    pick(SEGMENTS[next]!.id);
    radios.current[next]?.focus();
  };

  return (
    <div className={styles.pantry} data-testid="recipes">
      <div className={styles.head}>
        <h2 className={styles.heading}>Recipes</h2>
        <div className={styles.headActions}>
          <Link to="/pantry" className={styles.link}>
            Pantry
          </Link>
          <button type="button" className={styles.plus} aria-label="Add recipe" onClick={() => setAdding(true)}>
            +
          </button>
        </div>
      </div>
      <div role="radiogroup" aria-label="Show" className={styles.segments}>
        {SEGMENTS.map((s, index) => (
          <button
            key={s.id}
            ref={(el) => {
              radios.current[index] = el;
            }}
            type="button"
            role="radio"
            aria-checked={(s.id === 'can') === canOnly}
            tabIndex={(s.id === 'can') === canOnly ? 0 : -1}
            className={styles.segment}
            onClick={() => pick(s.id)}
            onKeyDown={(e) => onKey(e, index)}
          >
            {s.name}
          </button>
        ))}
      </div>
      {all.length === 0 ? (
        <EmptyState title="Add your first recipe" text="Save what you cook, and see which recipes you can make from what is in stock." />
      ) : shown.length === 0 ? (
        <EmptyState title="Nothing you can make yet" text="Restock the ingredients of a recipe, or check All to see what is missing." />
      ) : (
        <ul className={styles.rows} aria-label="Recipes">
          {shown.map((m) => (
            <ListRow key={m.recipe.id} title={m.recipe.name} caption={progressLabel(m)} captionTone={m.canMake ? undefined : 'warn'} onOpen={() => navigate(`/pantry/recipes/${m.recipe.id}`)} />
          ))}
        </ul>
      )}
      {adding ? (
        <RecipeSheet
          title="New recipe"
          initial={{ name: '', instructions: '', lines: '' }}
          onClose={() => setAdding(false)}
          onSave={async (input) => {
            await createRecipe(db, deps, householdId, input);
            setAdding(false);
          }}
        />
      ) : null}
    </div>
  );
}
