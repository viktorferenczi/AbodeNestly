import { describe, expect, it } from 'vitest';
import { buildPullSql } from '../_lib/sync/pull.ts';
import { SYNC_TABLES } from '../_lib/sync/tables.ts';

describe('maintenance task and contractor sync', () => {
  const cases: Array<[string, string[]]> = [
    ['maint_task', ['house_id', 'asset_id', 'title', 'description', 'rrule', 'next_due', 'assigned_to', 'season', 'deleted_at']],
    ['contractor', ['name', 'trade', 'phone', 'email', 'notes', 'deleted_at']],
  ];

  it.each(cases)('MAINT-03: %s is pulled by household and pushed with its own columns', (table, columns) => {
    expect(SYNC_TABLES[table]).toEqual({ scope: 'household_id', push: true, columns });
    expect(buildPullSql()).toContain(`select '${table}' as t`);
  });
});
