import type { DoneTaskResponse, MaintLog, MaintLogInput, MaintTask } from '@abodenestly/contract';
import type { Queryable } from './queryable.ts';
import { recordTaskDone } from './activity.ts';
import { ApiError } from './errors.ts';
import { nextDue } from './recurrence.ts';

const LOG_COLUMNS = `id, household_id, task_id, asset_id, done_at, done_by, contractor_id, cost, notes,
  created_at, updated_at, deleted_at, sync_seq`;
const TASK_COLUMNS = `id, household_id, house_id, asset_id, title, description, rrule, next_due, assigned_to, season,
  created_at, updated_at, deleted_at, sync_seq`;

// date columns arrive as a Date at local midnight, numeric and bigint as strings.
type DateCol = Date | string | null;
type LogRow = Omit<MaintLog, 'done_at' | 'cost' | 'sync_seq'> & { done_at: DateCol; cost: string | number | null; sync_seq: string | number };
type TaskRow = Omit<MaintTask, 'next_due' | 'sync_seq'> & { next_due: DateCol; sync_seq: string | number };

const isoDate = (d: DateCol): string | null => {
  if (d === null || typeof d === 'string') return d;
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
};

const toLog = (r: LogRow): MaintLog => ({
  ...r,
  done_at: isoDate(r.done_at) as string,
  cost: r.cost === null ? null : Number(r.cost),
  sync_seq: Number(r.sync_seq),
});
const toTask = (r: TaskRow): MaintTask => ({ ...r, next_due: isoDate(r.next_due), sync_seq: Number(r.sync_seq) });

// MAINT-05: finishing a task writes the maint_log row and, for a recurring task, moves next_due to the next occurrence
// of its RRULE; a one-off task keeps its date. Runs inside withUser, so RLS limits every row to households the caller
// belongs to and a task they cannot see is a 404. Everything is checked before the log is written, so a rejected
// call leaves no log behind (AC4), and one transaction covers the log, the roll and the activity row.
export async function completeTask(client: Queryable, userId: string, taskId: string, input: MaintLogInput): Promise<DoneTaskResponse> {
  const found = await client.query(
    `select ${TASK_COLUMNS.split(',').map((c) => `t.${c.trim()}`).join(', ')}, h.module_maintenance as enabled
       from maint_task t join household h on h.id = t.household_id
      where t.id = $1 and t.deleted_at is null and h.deleted_at is null`,
    [taskId],
  );
  const row = found.rows[0] as (TaskRow & { enabled: boolean }) | undefined;
  if (!row) throw new ApiError(404, 'not_found', 'Task not found');
  if (!row.enabled) throw new ApiError(403, 'module_disabled', 'The maintenance module is off');
  const task = toTask(row);

  const doneBy = input.done_by === undefined ? userId : input.done_by;
  if (doneBy) {
    const m = await client.query('select 1 from member where household_id = $1 and user_id = $2 and left_at is null', [task.household_id, doneBy]);
    if (!m.rows[0]) throw new ApiError(400, 'validation', 'done_by is not a member of the household');
  }
  if (input.contractor_id) {
    const c = await client.query('select 1 from contractor where id = $1 and household_id = $2 and deleted_at is null', [input.contractor_id, task.household_id]);
    if (!c.rows[0]) throw new ApiError(400, 'validation', 'contractor_id is not a contractor of the household');
  }
  // Computed before any write so an unreadable rule rejects the call without a log.
  const due = task.rrule ? nextDue(task.rrule, task.next_due, input.done_at) : null;

  const log = await client.query(
    `insert into maint_log (household_id, task_id, asset_id, done_at, done_by, contractor_id, cost, notes)
     values ($1, $2, $3, $4, $5, $6, $7, $8) returning ${LOG_COLUMNS}`,
    [task.household_id, taskId, task.asset_id, input.done_at, doneBy, input.contractor_id ?? null, input.cost ?? null, input.notes ?? null],
  );

  let result = task;
  if (task.rrule) {
    const upd = await client.query(`update maint_task set next_due = $1 where id = $2 returning ${TASK_COLUMNS}`, [due, taskId]);
    result = toTask(upd.rows[0] as TaskRow);
  }
  await recordTaskDone(client, task.household_id, taskId);
  return { log: toLog(log.rows[0] as LogRow), task: result };
}
