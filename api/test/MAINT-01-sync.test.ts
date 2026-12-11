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

describe('maintenance tables sync', () => {
  const cases: Array<[string, string[]]> = [
    ['asset', ['house_id', 'name', 'kind', 'brand', 'model', 'serial', 'room', 'purchase_date', 'purchase_price', 'warranty_until', 'notes', 'deleted_at']],
    ['contractor', ['name', 'trade', 'phone', 'email', 'notes', 'deleted_at']],
    ['maint_task', ['house_id', 'asset_id', 'title', 'description', 'rrule', 'next_due', 'assigned_to', 'season', 'deleted_at']],
    ['task_consumable', ['task_id', 'name', 'quantity', 'unit', 'deleted_at']],
    ['maint_log', ['task_id', 'asset_id', 'done_at', 'done_by', 'contractor_id', 'cost', 'notes', 'deleted_at']],
  ];

  it.each(cases)('MAINT: %s is pulled by household and pushed with its own columns', (table, columns) => {
    expect(SYNC_TABLES[table]).toEqual({ scope: 'household_id', push: true, columns });
    expect(buildPullSql()).toContain(`select '${table}' as t`);
  });

  it('MAINT: an asset upsert ignores the generated qr_code but rejects unknown columns', () => {
    const cols = (SYNC_TABLES.asset as { columns: readonly string[] }).columns;
    const { values } = buildUpsert('asset', cols, HOME, ROW, { name: 'Boiler', qr_code: 'abc' });
    expect(values).not.toContain('abc');
    expect(() => buildUpsert('asset', cols, HOME, ROW, { owner: 'x' })).toThrow(/Unknown column owner/);
  });
});
