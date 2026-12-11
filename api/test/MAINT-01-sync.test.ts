import { describe, expect, it } from 'vitest';
import { buildPullSql } from '../_lib/sync/pull.ts';
import { buildUpsert } from '../_lib/sync/push.ts';
import { SYNC_TABLES } from '../_lib/sync/tables.ts';

const HOME = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const ROW = '5c1f2c52-3c7e-4d44-9a0d-1b8d6f6f9c01';

describe('house sync (MAINT-01)', () => {
  it('MAINT-01: the house is pulled by household and pushed with its four fields', () => {
    expect(SYNC_TABLES.house).toEqual({
      scope: 'household_id',
      push: true,
      columns: ['name', 'address', 'build_year', 'notes', 'deleted_at'],
    });
    expect(buildPullSql()).toContain("select 'house' as t");
  });

  it('MAINT-01: an upsert may clear the optional fields and nothing else', () => {
    const cols = (SYNC_TABLES.house as { columns: readonly string[] }).columns;
    const { values } = buildUpsert('house', cols, HOME, ROW, { name: 'Home', address: null, build_year: null, notes: null });
    expect(values).toContain('Home');
    expect(() => buildUpsert('house', cols, HOME, ROW, { created_at: 'x' })).not.toThrow();
    expect(() => buildUpsert('house', cols, HOME, ROW, { owner: 'x' })).toThrow(/Unknown column owner/);
  });
});
