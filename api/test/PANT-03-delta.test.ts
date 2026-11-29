import { describe, expect, it, vi } from 'vitest';
import { isSyncPushRequest, type Mutation } from '@abodenestly/contract';
import { pushMutations } from '../_lib/sync/push.ts';

const HID = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const id = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;

const delta = (n: number, table = 'pantry_item', d = -1, reason = 'used'): Mutation =>
  ({
    id: id(n), table, op: 'delta', row_id: id(n + 100),
    data: { field: 'quantity', delta: d, reason }, client_ts: '2026-11-29T10:00:00Z',
  }) as Mutation;

function fakeClient(failInsert?: { code: string; message: string }) {
  const calls: Array<{ text: string; values?: unknown[] }> = [];
  return {
    calls,
    query: vi.fn(async (text: string, values?: unknown[]) => {
      calls.push({ text, values });
      if (text.startsWith('select record_sync_mutation')) return { rows: [{ fresh: true }] };
      if (failInsert && text.startsWith('insert into pantry_movement')) {
        throw Object.assign(new Error(failInsert.message), { code: failInsert.code });
      }
      return { rows: [] };
    }),
  };
}

describe('PANT-03 delta push', () => {
  it('PANT-03: AC1: a pantry_item delta issues exactly one pantry_movement insert with the mutation id', async () => {
    const c = fakeClient();
    const m = delta(1, 'pantry_item', -1, 'used');
    const res = await pushMutations(c, HID, [m]);
    expect(res).toEqual({ applied: [id(1)], rejected: [] });
    const inserts = c.calls.filter((q) => q.text.startsWith('insert'));
    expect(inserts).toHaveLength(1);
    expect(inserts[0]!.text).toContain('insert into pantry_movement (id, household_id, pantry_item_id, delta, reason)');
    expect(inserts[0]!.values).toEqual([id(1), HID, id(101), -1, 'used']);
    expect(c.calls.some((q) => /update pantry_item/.test(q.text))).toBe(false);
  });

  it('PANT-03: AC2: a delta on another table is validation and issues no insert', async () => {
    const c = fakeClient();
    const res = await pushMutations(c, HID, [delta(1, 'store'), delta(2, 'list_item')]);
    expect(res.applied).toEqual([]);
    expect(res.rejected.map((r) => [r.id, r.reason])).toEqual([
      [id(1), 'validation'],
      [id(2), 'validation'],
    ]);
    expect(c.calls.some((q) => q.text.startsWith('insert'))).toBe(false);
  });

  it('PANT-03: a delta aimed at the pull-only pantry_movement table is validation', async () => {
    const c = fakeClient();
    const res = await pushMutations(c, HID, [delta(1, 'pantry_movement')]);
    expect(res.rejected).toMatchObject([{ id: id(1), reason: 'validation' }]);
    expect(c.calls.some((q) => q.text.startsWith('insert'))).toBe(false);
  });

  it('PANT-03: a direct upsert to pantry_movement is validation (pull-only)', async () => {
    const c = fakeClient();
    const m = {
      id: id(1), table: 'pantry_movement', op: 'upsert', row_id: id(101),
      data: { delta: 5, reason: 'added' }, client_ts: '2026-11-29T10:00:00Z',
    } as Mutation;
    const res = await pushMutations(c, HID, [m]);
    expect(res.rejected).toMatchObject([{ id: id(1), reason: 'validation' }]);
    expect(c.calls.some((q) => q.text.startsWith('insert'))).toBe(false);
  });

  it('PANT-03: maps a foreign-key failure (item missing or in another household) to validation and continues', async () => {
    const c = fakeClient({ code: '23503', message: 'violates foreign key' });
    const res = await pushMutations(c, HID, [delta(1)]);
    expect(res.rejected).toEqual([{ id: id(1), reason: 'validation', detail: 'violates foreign key' }]);
    expect(c.calls.some((q) => q.text.startsWith('rollback to savepoint'))).toBe(true);
  });

  it('PANT-03: maps the non-zero check failure to validation', async () => {
    const c = fakeClient({ code: '23514', message: 'pantry_movement_delta_nonzero' });
    const res = await pushMutations(c, HID, [delta(1, 'pantry_item', 0)]);
    expect(res.rejected).toMatchObject([{ id: id(1), reason: 'validation' }]);
  });

  it('PANT-03: rethrows an unexpected database error', async () => {
    const c = fakeClient({ code: '08006', message: 'boom' });
    await expect(pushMutations(c, HID, [delta(1)])).rejects.toThrow('boom');
  });

  it('PANT-03: the request guard rejects a malformed delta for the whole request, and lets a zero delta through', () => {
    const req = (data: unknown) => ({
      household_id: HID,
      mutations: [{ ...delta(1), data }],
    });
    expect(isSyncPushRequest(req({ field: 'name', delta: 1, reason: 'used' }))).toBe(false);
    expect(isSyncPushRequest(req({ field: 'quantity', delta: '1', reason: 'used' }))).toBe(false);
    expect(isSyncPushRequest(req({ field: 'quantity', delta: 1, reason: 'bogus' }))).toBe(false);
    expect(isSyncPushRequest(req({ field: 'quantity', delta: 0, reason: 'adjusted' }))).toBe(true);
  });
});
