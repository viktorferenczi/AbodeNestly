import type { MaintTask } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { doneInput, markDone, newDoneForm, validateDone } from './MarkDone.ts';

const task = (over: Partial<MaintTask> = {}) =>
  ({
    id: 't1', household_id: 'h1', house_id: null, asset_id: 'a1', title: 'Service boiler', description: null, rrule: 'FREQ=MONTHLY;INTERVAL=1', next_due: '2027-03-12',
    assigned_to: null, season: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as MaintTask;

const mdeps = () => {
  let n = 0;
  return { uuid: () => `log${++n}`, now: () => '2026-12-11T10:00:00.000Z' };
};

type Queued = { table: string; op: string; row_id: string; data?: Record<string, unknown> };
async function outbox(db: Awaited<ReturnType<typeof openHouseholdDb>>) {
  return (await db.outbox.toArray()).map((r) => r.payload as Queued);
}

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-05: mark done', () => {
  it('AC1 the form starts on today and on me', () => {
    expect(newDoneForm('2026-12-11', 'u1')).toEqual({ doneAt: '2026-12-11', doneBy: 'u1', contractorId: '', cost: '', notes: '' });
    expect(newDoneForm('2026-12-11', null).doneBy).toBe('');
  });

  it('validates the date and the cost', () => {
    const f = newDoneForm('2026-12-11', 'u1');
    expect(validateDone(f)).toEqual({});
    expect(validateDone({ ...f, doneAt: '' })).toEqual({ doneAt: 'date' });
    expect(validateDone({ ...f, cost: '12,50' })).toEqual({});
    expect(validateDone({ ...f, cost: 'abc' })).toEqual({ cost: 'cost' });
    expect(validateDone({ ...f, cost: '-3' })).toEqual({ cost: 'cost' });
  });

  it('AC2 builds the request body', () => {
    expect(doneInput({ doneAt: '2026-12-11', doneBy: 'u1', contractorId: 'c1', cost: '49,90', notes: ' flushed ' })).toEqual({
      done_at: '2026-12-11', done_by: 'u1', contractor_id: 'c1', cost: 49.9, notes: 'flushed',
    });
    expect(doneInput(newDoneForm('2026-12-11', null))).toMatchObject({ done_by: null, contractor_id: null, cost: null, notes: null });
  });

  it('AC2 online the server answer is stored and nothing is queued', async () => {
    const db = await openHouseholdDb('h1');
    const api = new FakeApiClient();
    const log = { id: 'srv1', household_id: 'h1', task_id: 't1', asset_id: 'a1', done_at: '2026-12-11', done_by: 'u1', contractor_id: null, cost: null, notes: null, deleted_at: null, created_at: 'x', updated_at: 'x', sync_seq: 5 };
    api.doneTaskResult = { ok: true, value: { log, task: task({ next_due: '2027-01-11', sync_seq: 6 }) } } as never;
    const out = await markDone({ db, api, online: () => true }, { householdId: 'h1', task: task(), form: newDoneForm('2026-12-11', 'u1') });
    expect(out).toEqual({ status: 'saved', logId: 'srv1', nextDue: '2027-01-11' });
    expect(api.doneTaskCalls).toHaveLength(1);
    expect((await db.maint_task.get('t1'))?.next_due).toBe('2027-01-11');
    expect((await db.maint_log.get('srv1'))?.done_at).toBe('2026-12-11');
    expect(await outbox(db)).toEqual([]);
  });

  it('AC3 offline the log and the task date are queued, the date rolled by the same rule', async () => {
    const db = await openHouseholdDb('h1');
    await db.maint_task.put(task());
    const api = new FakeApiClient();
    const out = await markDone({ db, api, online: () => false, mutate: mdeps() }, { householdId: 'h1', task: task(), form: newDoneForm('2026-12-11', 'u1') });
    expect(api.doneTaskCalls).toEqual([]);
    expect(out.status).toBe('queued');
    // Monthly, due 12 Mar 2027, done 11 Dec 2026: the series stays on the 12th, the next after the done date is 12 Dec 2026... at least a day on.
    const next = (out as { nextDue: string }).nextDue;
    expect(next).toMatch(/^\d{4}-\d{2}-12$/);
    expect(next > '2026-12-11').toBe(true);
    const q = await outbox(db);
    expect(q.map((r) => `${r.table}:${r.op}`)).toEqual(['maint_log:upsert', 'maint_task:upsert']);
    expect(q[0]).toMatchObject({ row_id: 'log1', data: { task_id: 't1', asset_id: 'a1', done_at: '2026-12-11', done_by: 'u1' } });
    expect(q[1]).toMatchObject({ row_id: 't1', data: { next_due: next } });
    expect((await db.maint_task.get('t1'))?.next_due).toBe(next);
  });

  it('AC3 a network failure online falls back to the queue', async () => {
    const db = await openHouseholdDb('h1');
    await db.maint_task.put(task());
    const api = new FakeApiClient(); // default answer: network error
    const out = await markDone({ db, api, online: () => true, mutate: mdeps() }, { householdId: 'h1', task: task(), form: newDoneForm('2026-12-11', 'u1') });
    expect(api.doneTaskCalls).toHaveLength(1);
    expect(out.status).toBe('queued');
    expect((await outbox(db)).map((r) => r.table)).toEqual(['maint_log', 'maint_task']);
  });

  it('a one-off queues the log only and keeps its date', async () => {
    const db = await openHouseholdDb('h1');
    const t = task({ rrule: null });
    await db.maint_task.put(t);
    const out = await markDone({ db, api: new FakeApiClient(), online: () => false, mutate: mdeps() }, { householdId: 'h1', task: t, form: newDoneForm('2026-12-11', 'u1') });
    expect(out).toMatchObject({ status: 'queued', nextDue: '2027-03-12' });
    expect((await outbox(db)).map((r) => r.table)).toEqual(['maint_log']);
  });

  it('a server refusal is returned and nothing is written', async () => {
    const db = await openHouseholdDb('h1');
    const api = new FakeApiClient();
    api.doneTaskResult = { ok: false, error: { code: 'validation' } } as never;
    const out = await markDone({ db, api, online: () => true }, { householdId: 'h1', task: task(), form: newDoneForm('2026-12-11', 'u1') });
    expect(out).toEqual({ status: 'error', code: 'validation' });
    expect(await outbox(db)).toEqual([]);
    expect(await db.maint_log.count()).toBe(0);
  });
});
