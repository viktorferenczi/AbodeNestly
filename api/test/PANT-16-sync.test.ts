import { describe, expect, it } from 'vitest';
import { buildPullSql } from '../_lib/sync/pull.ts';
import { buildUpsert, pushMutations } from '../_lib/sync/push.ts';
import { SYNC_TABLES } from '../_lib/sync/tables.ts';

const HOME = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const ROW = '5c1f2c52-3c7e-4d44-9a0d-1b8d6f6f9c01';

describe('notification sync (PANT-16-sync)', () => {
  it('PANT-16: the inbox is pulled by household and a client may push only read_at', () => {
    expect(SYNC_TABLES.notification).toEqual({ scope: 'household_id', push: true, columns: ['read_at'], deletable: false });
    expect(buildPullSql()).toContain("select 'notification' as t");
  });

  it('PANT-16: a read_at upsert updates the existing row and never writes the notice text', () => {
    const { update, values } = buildUpsert('notification', ['read_at'], HOME, ROW, { read_at: '2026-12-09T08:00:00.000Z' });
    expect(update).toContain('update notification as t set household_id = $2, read_at = $3');
    expect(values).toEqual([ROW, HOME, '2026-12-09T08:00:00.000Z']);
  });

  it('PANT-16: a push that names any other column is rejected', () => {
    expect(() => buildUpsert('notification', ['read_at'], HOME, ROW, { title: 'hacked' })).toThrow(/Unknown column title/);
    expect(() => buildUpsert('notification', ['read_at'], HOME, ROW, { user_id: HOME })).toThrow(/Unknown column user_id/);
  });

  it('PANT-16: a delete on notification is a validation rejection, not a SQL error that fails the batch', async () => {
    const statements: string[] = [];
    const client = {
      query: async (text: string) => {
        statements.push(text);
        return { rows: text.includes('record_sync_mutation') ? [{ fresh: true }] : [] };
      },
    };
    const m = { id: ROW, table: 'notification', op: 'delete', row_id: ROW, client_ts: '2026-12-09T08:00:00.000Z' } as const;
    const res = await pushMutations(client, HOME, [m]);
    expect(res.applied).toEqual([]);
    expect(res.rejected).toMatchObject([{ id: ROW, reason: 'validation' }]);
    expect(statements.some((s) => s.includes('deleted_at'))).toBe(false);
  });
});
