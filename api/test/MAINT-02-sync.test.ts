import { describe, expect, it } from 'vitest';
import { buildPullSql } from '../_lib/sync/pull.ts';
import { buildUpsert } from '../_lib/sync/push.ts';
import { SYNC_TABLES, TABLE_MODULE } from '../_lib/sync/tables.ts';

const HOME = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const ROW = '5c1f2c52-3c7e-4d44-9a0d-1b8d6f6f9c01';

describe('asset sync (MAINT-02)', () => {
  it('MAINT-02: the asset is pulled by household, pushed with its editable fields, and belongs to the maintenance module', () => {
    expect(SYNC_TABLES.asset).toMatchObject({ scope: 'household_id', push: true });
    expect(buildPullSql()).toContain("select 'asset' as t");
    expect(TABLE_MODULE.asset).toBe('maintenance');
  });

  it('MAINT-02: an upsert may set the editable fields and clear the optional ones, but never the QR code', () => {
    const cols = (SYNC_TABLES.asset as { columns: readonly string[] }).columns;
    const { values } = buildUpsert('asset', cols, HOME, ROW, { name: 'Boiler', serial: 'SN-1', purchase_price: 1200.5, warranty_until: null });
    expect(values).toContain('Boiler');
    expect(() => buildUpsert('asset', cols, HOME, ROW, { qr_code: 'abc' })).toThrow(/Unknown column qr_code/);
    expect(() => buildUpsert('asset', cols, HOME, ROW, { owner: 'x' })).toThrow(/Unknown column owner/);
  });
});
