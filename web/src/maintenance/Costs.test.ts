import type { Asset, MaintLog } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { barShare, costReport, costYears } from './Costs.ts';

const log = (id: string, done_at: string, cost: number | null, over: Partial<MaintLog> = {}) =>
  ({ id, household_id: 'h1', task_id: 't1', asset_id: 'a1', done_at, done_by: null, contractor_id: null, cost, notes: null, deleted_at: null, created_at: 'x', updated_at: 'x', sync_seq: 1, ...over }) as MaintLog;
const assets = [{ id: 'a1', name: 'Boiler' }, { id: 'a2', name: 'Washer' }] as Pick<Asset, 'id' | 'name'>[];

describe('MAINT-10: cost report', () => {
  const logs = [log('1', '2026-01-10', 120.5), log('2', '2026-01-20', 30), log('3', '2026-03-05', 49.9, { asset_id: 'a2' }), log('4', '2026-03-06', 10, { asset_id: null }), log('5', '2025-12-31', 999)];

  it('AC2 the total is the sum and each asset has a row, largest first', () => {
    const r = costReport(logs, assets, 2026, 'EUR');
    expect(r.total).toBe(210.4);
    expect(r.currency).toBe('EUR');
    expect(r.by_asset).toEqual([
      { asset_id: 'a1', asset_name: 'Boiler', total: 150.5 },
      { asset_id: 'a2', asset_name: 'Washer', total: 49.9 },
      { asset_id: null, asset_name: '', total: 10 },
    ]);
  });

  it('AC3 each month matches the sum of that month, and there are always twelve', () => {
    const r = costReport(logs, assets, 2026, 'EUR');
    expect(r.by_month).toHaveLength(12);
    expect(r.by_month.map((m) => m.total)).toEqual([150.5, 0, 59.9, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
    expect(r.by_month.reduce((a, m) => a + m.total, 0)).toBeCloseTo(r.total, 2);
  });

  it('leaves out logs with no cost, deleted logs and other years; sums in cents', () => {
    const r = costReport([log('a', '2026-02-01', null), log('b', '2026-02-02', 5, { deleted_at: 'x' }), log('c', '2026-02-03', 0.1), log('d', '2026-02-04', 0.2)], assets, 2026, 'EUR');
    expect(r.total).toBe(0.3);
    expect(r.by_asset).toHaveLength(1);
    expect(costReport(logs, assets, 2024, 'EUR')).toMatchObject({ total: 0, by_asset: [] });
  });

  it('offers every costed year and the current one, newest first', () => {
    expect(costYears(logs, '2026-12-12')).toEqual([2026, 2025]);
    expect(costYears([], '2026-12-12')).toEqual([2026]);
    expect(costYears([log('x', '2023-01-01', null)], '2026-12-12')).toEqual([2026]);
  });

  it('scales a bar to the largest value', () => {
    expect(barShare(50, 200)).toBe(25);
    expect(barShare(5, 0)).toBe(0);
  });
});
