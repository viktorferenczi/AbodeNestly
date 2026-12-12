import type { MaintLog, MaintLogInput, MaintTask } from '@abodenestly/contract';
import type { ApiClient } from '../core/api/apiClient.ts';
import { isISODate } from '../lib/dates.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';
import { rollNextDue } from './Tasks.ts';

/** What the E4 sheet edits, as typed. `doneBy` is a user id, or empty for nobody. */
export type DoneForm = { doneAt: string; doneBy: string; contractorId: string; cost: string; notes: string };

/** DESIGN E4: the date is today and the person who did it is the one tapping. */
export const newDoneForm = (today: string, me: string | null): DoneForm => ({ doneAt: today, doneBy: me ?? '', contractorId: '', cost: '', notes: '' });

export type DoneProblems = { doneAt?: 'date'; cost?: 'cost' };

/** The date has to be a real day; a cost, when given, a non-negative amount with up to two decimals. */
export function validateDone(f: DoneForm): DoneProblems {
  const out: DoneProblems = {};
  if (!isISODate(f.doneAt.trim())) out.doneAt = 'date';
  if (f.cost.trim() && !/^\d+([.,]\d{1,2})?$/.test(f.cost.trim())) out.cost = 'cost';
  return out;
}

const orNull = (s: string) => (s.trim() === '' ? null : s.trim());

export const doneInput = (f: DoneForm): MaintLogInput => ({
  done_at: f.doneAt.trim(),
  done_by: orNull(f.doneBy),
  contractor_id: orNull(f.contractorId),
  cost: f.cost.trim() ? Number(f.cost.trim().replace(',', '.')) : null,
  notes: orNull(f.notes),
});

export type DoneDeps = {
  db: HouseholdDb;
  api: Pick<ApiClient, 'doneTask'>;
  online: () => boolean;
  mutate?: Partial<MutateDeps>;
};

export type DoneOutcome =
  /** The server wrote the log and rolled the date. */
  | { status: 'saved'; logId: string; nextDue: string | null }
  /** Written locally and queued: the date is the local roll, which the server's later pull will confirm. */
  | { status: 'queued'; logId: string; nextDue: string | null }
  | { status: 'error'; code: 'validation' | 'not_found' | 'forbidden' | 'module_disabled' | 'unknown' };

/** The log and the task as the device knows them, written in one transaction without queueing anything. */
async function storeServerResult(db: HouseholdDb, log: MaintLog, task: MaintTask) {
  await db.transaction('rw', db.maint_log, db.maint_task, async () => {
    await db.maint_log.put(log);
    await db.maint_task.put(task);
  });
}

/**
 * The offline path (SPEC §6.5, DESIGN E4): the log row and the task's new date commit locally and go to the outbox in
 * that order, so the log pushes first. A one-off keeps its date, and a rule this client cannot read leaves the date
 * for the server, so neither queues a task change.
 */
async function queueDone(deps: DoneDeps, householdId: string, task: MaintTask, input: MaintLogInput): Promise<DoneOutcome> {
  const { db } = deps;
  const m = deps.mutate ?? {};
  const logId = (m.uuid ?? (() => crypto.randomUUID()))();
  const now = (m.now ?? (() => new Date().toISOString()))();
  const rolled = rollNextDue(task, input.done_at);
  const log: MaintLog = {
    id: logId,
    household_id: householdId,
    task_id: task.id,
    asset_id: task.asset_id,
    done_at: input.done_at,
    done_by: input.done_by ?? null,
    contractor_id: input.contractor_id ?? null,
    cost: input.cost ?? null,
    notes: input.notes ?? null,
    deleted_at: null,
    created_at: now,
    updated_at: now,
    sync_seq: 0,
  };
  await db.transaction('rw', db.maint_log, db.maint_task, db.outbox, async () => {
    await mutate(db, m).upsert('maint_log', log);
    if (task.rrule && rolled && rolled !== task.next_due) await mutate(db, m).patch('maint_task', task.id, { next_due: rolled });
  });
  return { status: 'queued', logId, nextDue: task.rrule ? (rolled ?? task.next_due) : task.next_due };
}

/**
 * Marks a task done. Online it calls `POST /tasks/{id}/done` so the server rolls the date; with no network, or when the
 * request cannot reach the server, it queues the same change locally. Any other failure is shown and nothing is written.
 */
export async function markDone(deps: DoneDeps, input: { householdId: string; task: MaintTask; form: DoneForm }): Promise<DoneOutcome> {
  const body = doneInput(input.form);
  if (deps.online()) {
    const result = await deps.api.doneTask(input.task.id, body);
    if (result.ok) {
      await storeServerResult(deps.db, result.value.log, result.value.task);
      return { status: 'saved', logId: result.value.log.id, nextDue: result.value.task.next_due };
    }
    if (result.error.code !== 'network') {
      const code = result.error.code;
      return { status: 'error', code: code === 'validation' || code === 'not_found' || code === 'forbidden' || code === 'module_disabled' ? code : 'unknown' };
    }
  }
  return queueDone(deps, input.householdId, input.task, body);
}
