import { useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { RecipeSheet } from './RecipeSheet.tsx';
import {
  addMissingToList,
  deleteRecipe,
  draftOf,
  filterRecipes,
  ingredientLabel,
  missingToAdd,
  recipeRows,
  saveRecipe,
  stockLabel,
  targetList,
  type RecipeFilter,
} from './Recipes.ts';
import styles from './Pantry.module.css';

function useRecipeData() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;
  const sync = useSync();
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);
  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [recipes, ingredients, items, lists, listItems] = await Promise.all([
      db.recipe.where('household_id').equals(householdId).toArray(),
      db.recipe_ingredient.where('household_id').equals(householdId).toArray(),
      db.pantry_item.where('household_id').equals(householdId).toArray(),
      db.shopping_list.where('household_id').equals(householdId).toArray(),
      db.list_item.where('household_id').equals(householdId).toArray(),
    ]);
    return { recipes, ingredients, items, lists, listItems };
  }, [db, householdId]);
  const ready = status === 'ready' && modules.pantry && data != null && db != null && householdId != null;
  return { ready, data, db, householdId, modules, deps };
}

// DESIGN D6. Reads only the local database, so the match works offline and never calls GET /pantry/can-make.
export function RecipeList() {
  const { ready, data, db, householdId, deps } = useRecipeData();
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const [creating, setCreating] = useState(false);
  const radios = useRef<(HTMLButtonElement | null)[]>([]);

  const rows = useMemo(() => (data ? recipeRows(data.recipes, data.ingredients, data.items) : []), [data]);
  if (!ready || !data || !db || !householdId) return null;

  const filter: RecipeFilter = params.get('show') === 'can-make' ? 'can-make' : 'all';
  const shown = filterRecipes(rows, filter);
  const segments: Array<{ id: RecipeFilter; name: string }> = [
    { id: 'all', name: 'All' },
    { id: 'can-make', name: 'Can make' },
  ];
  const pick = (id: RecipeFilter) =>
    setParams(
      (cur) => {
        const out = new URLSearchParams(cur);
        if (id === 'all') out.delete('show');
        else out.set('show', id);
        return out;
      },
      { replace: true },
    );
  const onSegmentKey = (e: React.KeyboardEvent, index: number) => {
    const next = { ArrowRight: 1 - index, ArrowDown: 1 - index, ArrowLeft: 1 - index, ArrowUp: 1 - index, Home: 0, End: 1 }[e.key];
    if (next === undefined) return;
    e.preventDefault();
    pick(segments[next]!.id);
    radios.current[next]?.focus();
  };

  return (
    <div className={styles.pantry} data-testid="recipes">
      <Link to="/pantry" className={styles.back}>
        Pantry
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Recipes</h2>
        <button type="button" className={styles.plus} aria-label="Add recipe" onClick={() => setCreating(true)}>
          +
        </button>
      </div>
      {rows.length === 0 ? (
        <EmptyState
          title="No recipes yet"
          text="Save the recipes you cook, and see which ones you can make from what is in your pantry."
          action={
            <button type="button" className={styles.primary} onClick={() => setCreating(true)}>
              Add your first recipe
            </button>
          }
        />
      ) : (
        <>
          <div role="radiogroup" aria-label="Show" className={styles.segments}>
            {segments.map((s, index) => (
              <button
                key={s.id}
                ref={(el) => {
                  radios.current[index] = el;
                }}
                type="button"
                role="radio"
                aria-checked={s.id === filter}
                tabIndex={s.id === filter ? 0 : -1}
                className={styles.segment}
                onClick={() => pick(s.id)}
                onKeyDown={(e) => onSegmentKey(e, index)}
              >
                {s.name}
              </button>
            ))}
          </div>
          {shown.length === 0 ? (
            <EmptyState title="Nothing to cook right now" text="You are missing something for every recipe. Pick All to see what each one needs." />
          ) : (
            <ul className={styles.rows} aria-label="Recipes">
              {shown.map((r) => (
                <ListRow key={r.recipe.id} title={r.recipe.name} trailing={stockLabel(r)} onOpen={() => navigate(`/pantry/recipes/${r.recipe.id}`)} />
              ))}
            </ul>
          )}
        </>
      )}
      {creating ? (
        <RecipeSheet
          editing={false}
          initial={draftOf(null, [])}
          onClose={() => setCreating(false)}
          onSave={async (fields) => {
            const id = await saveRecipe(db, deps, { householdId, before: null, ...fields });
            setCreating(false);
            navigate(`/pantry/recipes/${id}`);
          }}
        />
      ) : null}
    </div>
  );
}

// DESIGN D7. Ingredients with a check mark or a highlighted "Missing", the instructions, "Add missing to list" (shopping on) and edit.
export function RecipeDetail() {
  const { id } = useParams();
  const { ready, data, db, householdId, modules, deps } = useRecipeData();
  const { session } = useAuth();
  const userId = session?.user.id ?? null;
  const [editing, setEditing] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const navigate = useNavigate();

  const row = useMemo(() => (data ? recipeRows(data.recipes, data.ingredients, data.items).find((r) => r.recipe.id === id) : undefined), [data, id]);
  if (!ready || !data || !db || !householdId) return null;

  if (!row) {
    return (
      <div className={styles.pantry} data-testid="recipe-detail">
        <Link to="/pantry/recipes" className={styles.back}>
          Recipes
        </Link>
        <EmptyState title="Recipe not found" text="It may have been deleted on another device." />
      </div>
    );
  }

  const list = targetList(data.lists);
  const missing = row.lines.filter((l) => !l.inStock);
  const toAdd = list ? missingToAdd(row.lines, data.listItems.filter((i) => i.list_id === list.id)) : [];

  async function addMissing() {
    if (!list || toAdd.length === 0) return;
    const n = await addMissingToList(db!, deps, { householdId: householdId!, listId: list.id, userId, lines: toAdd });
    setNotice(`Added ${n} ${n === 1 ? 'item' : 'items'} to ${list.name}`);
  }

  return (
    <div className={styles.pantry} data-testid="recipe-detail">
      <Link to="/pantry/recipes" className={styles.back}>
        Recipes
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>{row.recipe.name}</h2>
        <button type="button" className={styles.link} onClick={() => setEditing(true)}>
          Edit
        </button>
      </div>
      <p className={styles.caption}>{row.total === 0 ? 'No ingredients yet' : missing.length === 0 ? 'You have everything' : stockLabel(row)}</p>
      {row.total > 0 ? (
        <ul className={styles.rows} aria-label="Ingredients">
          {row.lines.map((l) => (
            <li key={l.ingredient.id} className={l.inStock ? styles.ingredient : `${styles.ingredient} ${styles.missing}`}>
              <span aria-hidden="true">{l.inStock ? '✓' : '•'}</span> {ingredientLabel(l.ingredient)}
              <span className={styles.caption}>{l.inStock ? ' · In stock' : ' · Missing'}</span>
            </li>
          ))}
        </ul>
      ) : null}
      {row.recipe.instructions ? (
        <section className={styles.section} aria-label="Instructions">
          <h3 className={styles.subheading}>Instructions</h3>
          <p className={styles.instructions}>{row.recipe.instructions}</p>
        </section>
      ) : null}
      {modules.shopping && missing.length > 0 ? (
        list ? (
          <button type="button" className={styles.primary} disabled={toAdd.length === 0} onClick={() => void addMissing()}>
            Add missing to list
          </button>
        ) : (
          <p className={styles.caption}>Create a shopping list to add what is missing.</p>
        )
      ) : null}
      {notice ? (
        <p role="status" className={styles.caption}>
          {notice}
        </p>
      ) : null}
      {editing ? (
        <RecipeSheet
          editing
          initial={draftOf(row.recipe, data.ingredients.filter((i) => i.recipe_id === row.recipe.id))}
          onClose={() => setEditing(false)}
          onSave={async (fields) => {
            await saveRecipe(db, deps, {
              householdId,
              before: { recipe: row.recipe, ingredients: data.ingredients.filter((i) => i.recipe_id === row.recipe.id) },
              ...fields,
            });
            setEditing(false);
          }}
          onDelete={async () => {
            await deleteRecipe(db, deps, row.recipe.id);
            setEditing(false);
            navigate('/pantry/recipes');
          }}
        />
      ) : null}
    </div>
  );
}
