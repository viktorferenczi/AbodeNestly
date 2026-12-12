import type { MaintLog } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { deleteLog, filterLogs, liveLogs, logFormOf, logYears, saveLog, whoName } from './Log.ts';

const log = (id: string, over: Partial<MaintLog> = {}) =>
  ({ id, household_id: 'h1', task_id: 't1', asset_id: 'a1', done_at: '2026-11-02', done_by: 'u1', contractor_id: null, cost: 20, notes: 'old', deleted_at: null, created_at: '2026-11-02T10:00:00Z', updated_at: '2026-11-02T10:00:00Z', sync_seq: 1, ...over }) as MaintLog;

const mdeps = () => {
  let n = 0;
  return { uuid: () => `m${++n}`, now: () => '2026-12-12T10:00:00.000Z' };
};
type Queued = { table: string; op: string; row_id: string; data?: Record<string, unknown> };
const outbox = async (db: Awaited<ReturnType<typeof openHouseholdDb>>) => (await db.outbox.toArray()).map((r) => r.payload as Queued);

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-06: log entries', () => {
  it('lists live entries newest first and filters by asset and year', () => {
    const rows = [log('a', { done_at: '2025-05-01', asset_id: 'a2' }), log('b', { done_at: '2026-11-02' }), log('c', { done_at: '2026-12-01' }), log('d', { deleted_at: 'x' })];
    expect(liveLogs(rows).map((l) => l.id)).toEqual(['c', 'b', 'a']);
    expect(logYears(rows)).toEqual(['2026', '2025']);
    expect(filterLogs(liveLogs(rows), { assetId: 'a2', year: '' }).map((l) => l.id)).toEqual(['a']);
    expect(filterLogs(liveLogs(rows), { assetId: '', year: '2026' }).map((l) => l.id)).toEqual(['c', 'b']);
  });

  it('names who did it', () => {
    const members = [{ member: { user_id: 'u2' }, profile: { display_name: 'Bo' } }] as never;
    expect(whoName('u1', 'u1', members)).toBe('Me');
    expect(whoName('u2', 'u1', members)).toBe('Bo');
    expect(whoName(null, 'u1', members)).toBeNull();
  });

  it('AC3/AC5 an edit queues only the edited columns and changes the local row', async () => {
    const db = await openHouseholdDb('h1');
    await db.maint_log.put(log('l1'));
    await saveLog(db, mdeps(), { id: 'l1', form: { ...logFormOf(log('l1')), cost: '35,5', notes: 'new notes' } });
    expect(await db.maint_log.get('l1')).toMatchObject({ cost: 35.5, notes: 'new notes' });
    const q = await outbox(db);
    expect(q).toHaveLength(1);
    expect(q[0]).toMatchObject({ table: 'maint_log', op: 'upsert', row_id: 'l1', data: { cost: 35.5, notes: 'new notes', done_at: '2026-11-02' } });
    expect(q[0]?.data).not.toHaveProperty('task_id');
  });

  it('AC4 a delete is soft: deleted_at is set and a delete is queued', async () => {
    const db = await openHouseholdDb('h1');
    await db.maint_log.put(log('l1'));
    await deleteLog(db, mdeps(), 'l1');
    expect((await db.maint_log.get('l1'))?.deleted_at).toBe('2026-12-12T10:00:00.000Z');
    expect(await outbox(db)).toMatchObject([{ table: 'maint_log', op: 'delete', row_id: 'l1' }]);
  });
});
