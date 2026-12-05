import { useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { RecipeSheet } from './RecipeSheet.tsx';
import { addMissingToList, ingredientLine, matchRecipe, progressLabel, updateRecipe } from './Recipes.ts';
import styles from './Pantry.module.css';

// DESIGN D7: name, ingredients with a check for what is in stock and the missing ones highlighted, instructions,
// "Add missing to list" (only with shopping on) and edit. Reads only the local database, so it works offline.
export function RecipeDetail() {
  const { id = '' } = useParams();
  const { status, db, household, modules } = useHousehold();
  const { session } = useAuth();
  const householdId = household?.id;
  const sync = useSync();
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const [editing, setEditing] = useState(false);
  const [listId, setListId] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [recipe, ingredients, items, conversions, lists] = await Promise.all([
      db.recipe.get(id),
      db.recipe_ingredient.where('recipe_id').equals(id).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
      db.unit_conversion.where('household_id').equals(householdId).toArray(),
      db.shopping_list.where('household_id').equals(householdId).toArray(),
    ]);
    return { recipe, ingredients, items, conversions, lists };
  }, [db, householdId, id]);

  if (status !== 'ready' || !modules.pantry || !data || !db || !householdId) return null;
  const { recipe } = data;
  if (!recipe || recipe.household_id !== householdId || recipe.deleted_at != null) {
    return (
      <div className={styles.pantry} data-testid="recipe-detail">
        <EmptyState title="This recipe is gone" text="It was deleted on another device." action={<Link to="/pantry/recipes">Recipes</Link>} />
      </div>
    );
  }

  const match = matchRecipe(recipe, data.ingredients, data.items, data.conversions);
  // D7: Add missing is for the household's own lists only, and only while shopping is on.
  const targets = data.lists.filter((l) => l.deleted_at == null && l.archived_at == null && !l.is_template).sort((a, b) => a.created_at.localeCompare(b.created_at));
  const target = targets.find((l) => l.id === listId) ?? targets[0];
  const missing = match.ingredients.filter((l) => !l.inStock);

  return (
    <div className={styles.pantry} data-testid="recipe-detail">
      <div className={styles.head}>
        <h2 className={styles.heading}>{recipe.name}</h2>
        <div className={styles.headActions}>
          <Link to="/pantry/recipes" className={styles.link}>
            Recipes
          </Link>
          <button type="button" className={styles.link} onClick={() => setEditing(true)}>
            Edit
          </button>
        </div>
      </div>
      <p className={styles.caption}>{match.total === 0 ? 'No ingredients yet' : progressLabel(match)}</p>
      <ul className={styles.rows} aria-label="Ingredients">
        {match.ingredients.map((l) => (
          <li key={l.ingredient.id} className={l.inStock ? undefined : styles.low} data-in-stock={l.inStock}>
            <span aria-hidden="true">{l.inStock ? '✓' : '•'}</span> {ingredientLine(l.ingredient)}
            <span className={styles.caption}>{l.inStock ? ' · in stock' : ' · missing'}</span>
          </li>
        ))}
      </ul>
      {recipe.instructions ? <p>{recipe.instructions}</p> : null}
      {modules.shopping && missing.length > 0 ? (
        <div className={styles.form}>
          {targets.length > 1 ? (
            <label className={styles.field}>
              List
              <select value={target?.id ?? ''} onChange={(e) => setListId(e.target.value)}>
                {targets.map((l) => (
                  <option key={l.id} value={l.id}>
                    {l.name}
                  </option>
                ))}
              </select>
            </label>
          ) : null}
          <button
            type="button"
            className={styles.primary}
            disabled={!target}
            onClick={() =>
              void addMissingToList(db, deps, { householdId, listId: target!.id, userId: session?.user.id ?? null, match }).then((n) =>
                setNotice(`Added ${n} ${n === 1 ? 'item' : 'items'} to ${target!.name}`),
              )
            }
          >
            Add missing to list
          </button>
          {!target ? <p className={styles.hint}>Create a shopping list first.</p> : null}
        </div>
      ) : null}
      {notice ? (
        <p role="status" aria-live="polite">
          {notice}
        </p>
      ) : null}
      {editing ? (
        <RecipeSheet
          title="Edit recipe"
          initial={{ name: recipe.name, instructions: recipe.instructions ?? '', lines: match.ingredients.map((l) => ingredientLine(l.ingredient)).join('\n') }}
          onClose={() => setEditing(false)}
          onSave={async (input) => {
            await updateRecipe(db, deps, recipe, data.ingredients, input);
            setEditing(false);
          }}
        />
      ) : null}
    </div>
  );
}
