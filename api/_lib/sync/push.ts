import type { Mutation, SyncPushResponse, SyncRejection } from '@abodenestly/contract';
import { addedFood, checkedOff, recordActivity, recordTaskDone, usedFood } from '../activity.ts';
import type { Queryable } from '../queryable.ts';
import { SERVER_OWNED, SYNC_TABLES, TABLE_MODULE, type ModuleName } from './tables.ts';

type Reason = SyncRejection['reason'];

// Thrown while applying one mutation; becomes a rejection, never a failed push.
export class Reject extends Error {
  constructor(
    public reason: Reason,
    message: string,
  ) {
    super(message);
  }
}

// RLS and privilege failures are 42501; constraint and data errors are classes 22 and 23. Anything
// else is a bug or an outage, so it propagates and rolls the whole push back as a 500.
export function classifyError(e: unknown): { reason: Reason; detail: string } | null {
  const err = e as { code?: unknown; message?: unknown } | null;
  if (typeof err?.code !== 'string') return null;
  const detail = typeof err.message === 'string' ? err.message : 'Rejected by the database';
  if (err.code === '42501') return { reason: 'rls_denied', detail };
  if (err.code.startsWith('22') || err.code.startsWith('23')) return { reason: 'validation', detail };
  return null;
}

// Upsert merge: only the columns present in `data` are written. Server-owned columns are dropped
// unless the table lists them explicitly (item_price.name_key, which a trigger normalises); any other
// key outside the table's column list is a validation error.
//
// A client patch carries only the changed columns, and Postgres checks NOT NULL on the proposed insert
// row before it looks for a conflict, so one `insert ... on conflict do update` rejects a patch that
// omits a required column (pantry_item.name, list_item.list_id) with 23502. An upsert is therefore an
// UPDATE of the existing row first, and the INSERT only runs when that touched nothing. Both statements
// take the same parameters: $1 id, $2 household_id, then one per key.
export function buildUpsert(
  table: string,
  columns: readonly string[],
  householdId: string,
  rowId: string,
  data: Record<string, unknown>,
): { update: string; insert: string; values: unknown[] } {
  const keys: string[] = [];
  for (const key of Object.keys(data)) {
    if (SERVER_OWNED.has(key) && !columns.includes(key)) continue;
    if (!columns.includes(key)) throw new Reject('validation', `Unknown column ${key} for ${table}`);
    keys.push(key);
  }
  const cols = ['id', 'household_id', ...keys];
  const values = [rowId, householdId, ...keys.map((k) => data[k] ?? null)];
  // deleted_at is server-timed: a client time could already sit past the CORE-10 30-day purge window,
  // which would hard-delete the tombstone before other devices pull it. Null still clears a tombstone.
  const placeholders = cols.map((c, i) =>
    c === 'deleted_at' ? `case when $${i + 1}::timestamptz is null then null else now() end` : `$${i + 1}`,
  );
  // household_id is always set (to the value the WHERE already requires) so a patch with no other
  // columns still updates the row and bumps sync_seq. An existing tombstone keeps its time so repeated
  // full-row upserts don't slide the purge window.
  const sets = ['household_id', ...keys].map((c) => {
    const n = cols.indexOf(c) + 1;
    return c === 'deleted_at'
      ? `deleted_at = case when $${n}::timestamptz is null then null else coalesce(t.deleted_at, now()) end`
      : `${c} = $${n}`;
  });
  return {
    // The household_id guard keeps an upsert from touching a row that belongs to another household.
    update: `update ${table} as t set ${sets.join(', ')} where t.id = $1 and t.household_id = $2 returning t.id`,
    // No row to update: create it. A conflict here means the id lives in another household (or is
    // invisible to this user), which inserts nothing.
    insert:
      `insert into ${table} as t (${cols.join(', ')}) values (${placeholders.join(', ')}) ` +
      'on conflict (id) do nothing returning t.id',
    values,
  };
}

// A quantity delta is a movement, never an update of pantry_item.quantity: the X5 trigger applies it, so
// concurrent offline edits add up. The movement takes the mutation id (a second replay guard) and the
// trigger sets actor_id from auth.uid(). No clamp: quantity may go below zero (SPEC §5).
const DELTA_SQL =
  'insert into pantry_movement (id, household_id, pantry_item_id, delta, reason) values ($1, $2, $3, $4, $5)';

type Outcome = 'created' | 'updated' | 'deleted' | 'delta';

async function apply(client: Queryable, householdId: string, m: Mutation): Promise<Outcome> {
  const def = SYNC_TABLES[m.table];
  if (!def) throw new Reject('unknown_table', `Unknown table ${m.table}`);
  if (!def.push) throw new Reject('validation', `${m.table} is read-only through sync`);
  if (m.op === 'delta') {
    // The contract types delta as pantry_item-only, but the guard leaves the table to us; widen to compare.
    const table: string = m.table;
    if (table !== 'pantry_item') throw new Reject('validation', 'delta is only allowed on pantry_item.quantity');
    // An item in another household or one that does not exist fails the composite FK (23503), and a
    // zero or NaN delta fails the check (23514); classifyError turns both into `validation`.
    await client.query(DELTA_SQL, [m.id, householdId, m.row_id, m.data.delta, m.data.reason]);
    return 'delta';
  }
  if (m.op === 'delete') {
    if (def.deletable === false) throw new Reject('validation', `${m.table} rows cannot be deleted through sync`);
    const res = await client.query(
      `update ${m.table} set deleted_at = now() where id = $1 and household_id = $2 returning id`,
      [m.row_id, householdId],
    );
    // Missing or another household's row look the same to the caller.
    if (res.rows.length === 0) throw new Reject('rls_denied', 'Row not found in this household');
    return 'deleted';
  }
  const { update, insert, values } = buildUpsert(m.table, def.columns, householdId, m.row_id, m.data);
  if ((await client.query(update, values)).rows.length > 0) return 'updated';
  if ((await client.query(insert, values)).rows.length === 0) throw new Reject('rls_denied', 'Row belongs to another household');
  return 'created';
}

// X6: the feed sentence for an action a push just applied. Only the four feed actions write a row: a list item checked off
// (not one that was already checked), pantry food added or used, a task finished, and (outside sync) a member joined.
// The name comes from the stored row, because a patch carries only the changed columns. No row means nothing to say.
async function nameOf(client: Queryable, table: 'list_item' | 'pantry_item', householdId: string, rowId: string): Promise<string | null> {
  const { rows } = await client.query(`select name from ${table} where id = $1 and household_id = $2`, [rowId, householdId]);
  return typeof rows[0]?.name === 'string' ? rows[0].name : null;
}

async function wasChecked(client: Queryable, householdId: string, rowId: string): Promise<boolean> {
  const { rows } = await client.query('select checked from list_item where id = $1 and household_id = $2', [rowId, householdId]);
  return rows[0]?.checked === true;
}

async function writeActivity(client: Queryable, householdId: string, m: Mutation, outcome: Outcome, alreadyChecked: boolean): Promise<void> {
  const table: string = m.table;
  if (table === 'list_item' && m.op === 'upsert' && m.data.checked === true && !alreadyChecked) {
    const name = await nameOf(client, 'list_item', householdId, m.row_id);
    if (name) await recordActivity(client, householdId, { module: 'shopping', entity: 'list_item', entityId: m.row_id, action: 'checked', what: checkedOff(name) });
  } else if (table === 'pantry_item' && outcome === 'delta' && m.op === 'delta' && (m.data.reason === 'used' || m.data.reason === 'added')) {
    const name = await nameOf(client, 'pantry_item', householdId, m.row_id);
    if (name) {
      const used = m.data.reason === 'used';
      await recordActivity(client, householdId, { module: 'pantry', entity: 'pantry_item', entityId: m.row_id, action: used ? 'used' : 'added', what: used ? usedFood(name) : addedFood(name) });
    }
  } else if (table === 'pantry_item' && outcome === 'created') {
    const name = await nameOf(client, 'pantry_item', householdId, m.row_id);
    if (name) await recordActivity(client, householdId, { module: 'pantry', entity: 'pantry_item', entityId: m.row_id, action: 'added', what: addedFood(name) });
  } else if (table === 'maint_log' && outcome === 'created') {
    const { rows } = await client.query('select task_id from maint_log where id = $1 and household_id = $2', [m.row_id, householdId]);
    if (typeof rows[0]?.task_id === 'string') await recordTaskDone(client, householdId, rows[0].task_id);
  }
}

// The modules the household has switched off (X7). Read once per push, and only when a mutation names a module table.
// No household row (it cannot happen for a member) means nothing is switched off.
async function disabledModules(client: Queryable, householdId: string): Promise<ReadonlySet<ModuleName>> {
  const { rows } = await client.query(
    'select module_shopping, module_pantry, module_maintenance from household where id = $1',
    [householdId],
  );
  const row = rows[0] as { module_shopping: boolean; module_pantry: boolean; module_maintenance: boolean } | undefined;
  const off = new Set<ModuleName>();
  if (row?.module_shopping === false) off.add('shopping');
  if (row?.module_pantry === false) off.add('pantry');
  if (row?.module_maintenance === false) off.add('maintenance');
  return off;
}

// Applies mutations in order inside the caller's transaction. Each runs in its own savepoint so a
// rejection undoes only that mutation (and its idempotency record); the rest still apply.
export async function pushMutations(
  client: Queryable,
  householdId: string,
  mutations: Mutation[],
): Promise<SyncPushResponse> {
  const applied: string[] = [];
  const rejected: SyncRejection[] = [];
  // Take the household's sync lock (same key as set_sync_fields, #514) before any row lock. A plain
  // UPDATE locks its row first and the trigger takes this lock after, so without this a push that
  // already holds the lock could deadlock with a concurrent soft delete.
  if (mutations.length > 0) {
    await client.query("select pg_advisory_xact_lock(hashtextextended('sync_seq:' || $1::uuid::text, 0))", [householdId]);
  }
  const off = mutations.some((m) => SYNC_TABLES[m.table] && TABLE_MODULE[m.table])
    ? await disabledModules(client, householdId)
    : new Set<ModuleName>();
  for (const m of mutations) {
    // Unknown tables need no database round trip and are never recorded as applied.
    if (!SYNC_TABLES[m.table]) {
      rejected.push({ id: m.id, reason: 'unknown_table', detail: `Unknown table ${m.table}` });
      continue;
    }
    // A switched-off module rejects only its own tables. Nothing is recorded or applied, and no activity row is written (X6).
    const module = TABLE_MODULE[m.table];
    if (module && off.has(module)) {
      rejected.push({ id: m.id, reason: 'module_disabled', detail: `The ${module} module is off` });
      continue;
    }
    await client.query('savepoint m');
    try {
      const fresh = (await client.query('select record_sync_mutation($1) as fresh', [m.id])).rows[0]?.fresh;
      if (fresh) {
        // Read before the write: a patch that sets checked on an already-checked item is not a new check-off.
        const alreadyChecked = m.table === 'list_item' && m.op === 'upsert' && m.data.checked === true && (await wasChecked(client, householdId, m.row_id));
        const outcome = await apply(client, householdId, m);
        await writeActivity(client, householdId, m, outcome, alreadyChecked);
      }
      await client.query('release savepoint m');
      applied.push(m.id);
    } catch (e) {
      const rejection = e instanceof Reject ? { reason: e.reason, detail: e.message } : classifyError(e);
      if (!rejection) throw e;
      await client.query('rollback to savepoint m');
      await client.query('release savepoint m');
      rejected.push({ id: m.id, ...rejection });
    }
  }
  return { applied, rejected };
}
