import { describe, expect, it } from 'vitest';
import { buildPullSql } from '../_lib/sync/pull.ts';
import { buildUpsert } from '../_lib/sync/push.ts';
import { SYNC_TABLES } from '../_lib/sync/tables.ts';

const HOME = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const ROW = '5c1f2c52-3c7e-4d44-9a0d-1b8d6f6f9c01';
const columns = ['task_id', 'asset_id', 'done_at', 'done_by', 'contractor_id', 'cost', 'notes', 'deleted_at'];

describe('maint_log sync', () => {
  it('MAINT-05: maint_log is pulled by household and pushed with its own columns', () => {
    expect(SYNC_TABLES.maint_log).toEqual({ scope: 'household_id', push: true, columns });
    expect(buildPullSql()).toContain("select 'maint_log' as t");
  });

  it('MAINT-06: an upsert may edit the cost and soft-delete, and rejects unknown columns', () => {
    const { values } = buildUpsert('maint_log', columns, HOME, ROW, { cost: 12.5, deleted_at: '2026-12-12T10:00:00Z', sync_seq: 9 });
    expect(values).toContain(12.5);
    expect(values).not.toContain(9);
    expect(() => buildUpsert('maint_log', columns, HOME, ROW, { owner: 'x' })).toThrow(/Unknown column owner/);
  });
});
