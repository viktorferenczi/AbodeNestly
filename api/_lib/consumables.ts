import type { ListItem } from '@abodenestly/contract';
import type { Queryable } from './queryable.ts';
import { ApiError } from './errors.ts';

// Every ListItem column, so the response is the row as sync would pull it. numeric and bigint arrive as strings.
const COLUMNS = `id, household_id, list_id, name, name_key, quantity, unit, note, barcode, checked, checked_at,
  checked_by, manual_position, source, pantry_item_id, maint_task_id, created_by, created_at, updated_at,
  deleted_at, sync_seq`;

type ItemRow = Omit<ListItem, 'quantity' | 'sync_seq'> & { quantity: string | number | null; sync_seq: string | number };

export function toListItem(r: ItemRow): ListItem {
  return {
    ...r,
    quantity: r.quantity === null ? null : Number(r.quantity),
    sync_seq: Number(r.sync_seq),
  };
}

// X3 (SPEC §9, MAINT-16): one list_item per consumable of the task, source `maintenance`, tagged with the task.
// A consumable is skipped when an unchecked line of the same name_key and task is already on the list, so a second
// call adds nothing; two consumables of one task that share a name_key become one line. Runs inside withUser, so
// RLS limits every row to households the caller belongs to and a task the caller cannot see is a 404.
export async function sendConsumablesToList(
  client: Queryable,
  userId: string,
  taskId: string,
  listId: string,
): Promise<ListItem[]> {
  const task = await client.query(
    `select t.household_id, h.module_shopping as enabled
       from maint_task t join household h on h.id = t.household_id
      where t.id = $1 and t.deleted_at is null and h.deleted_at is null`,
    [taskId],
  );
  const row = task.rows[0] as { household_id: string; enabled: boolean } | undefined;
  if (!row) throw new ApiError(404, 'not_found', 'Task not found');
  if (!row.enabled) throw new ApiError(403, 'module_disabled', 'The shopping module is off');

  const list = await client.query(
    `select id from shopping_list
      where id = $1 and household_id = $2 and deleted_at is null and archived_at is null and not is_template`,
    [listId, row.household_id],
  );
  if (!list.rows[0]) throw new ApiError(404, 'not_found', 'List not found');

  // The not-exists check below cannot see a line another transaction has not committed yet, so two calls for the
  // same task and list would both insert. A transaction-scoped advisory lock on the pair makes the second one wait
  // for the first to commit, and then its check sees the lines. (list_item has no unique index for maintenance lines.)
  await client.query('select pg_advisory_xact_lock(hashtext($1::text), hashtext($2::text))', [taskId, listId]);

  const { rows } = await client.query(
    `insert into list_item (household_id, list_id, name, quantity, unit, source, maint_task_id, created_by)
     select $1::uuid, $2::uuid, c.name, c.quantity, c.unit, 'maintenance', $3::uuid, $4::uuid
       from (select distinct on (name_key(tc.name)) tc.* from task_consumable tc
              where tc.task_id = $3::uuid and tc.deleted_at is null
              order by name_key(tc.name), tc.created_at, tc.id) c
      where not exists (
        select 1 from list_item l
         where l.list_id = $2::uuid and l.maint_task_id = $3::uuid and not l.checked and l.deleted_at is null
           and l.name_key = name_key(c.name))
      order by c.created_at, c.id
     returning ${COLUMNS}`,
    [row.household_id, listId, taskId, userId],
  );
  return rows.map((r) => toListItem(r as ItemRow));
}
