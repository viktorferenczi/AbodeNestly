import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('../_lib/auth.ts', async () => {
  const { ApiError } = await import('../_lib/errors.ts');
  return {
    verifyJwt: vi.fn(async (req: Request) => {
      if (!req.headers.get('authorization')) throw new ApiError(401, 'unauthorized', 'no token');
      return { sub: 'user-1', claims: { sub: 'user-1' }, token: 'tok' };
    }),
  };
});
vi.mock('../_lib/db.ts', () => ({ withUser: vi.fn() }));
vi.mock('pg', () => ({ default: { Pool: vi.fn(() => ({ connect: vi.fn() })) } }));

import handler from '../reports/maintenance-costs.ts';
import { withUser } from '../_lib/db.ts';
import { loadCostReport, toCostReport } from '../_lib/costs.ts';

const HOME = '5d1e7a90-3b2c-4f68-9a01-c7e8d9f0a1b2';
const BOILER = '2a6c1d3e-7b8f-4c90-8e21-5f4d3c2b1a09';
const ROOF = '9c0e1f2a-4b3d-4c5e-8f60-71829a3b4c5d';
const errCode = async (res: Response) => ((await res.json()) as { error: { code: string } }).error.code;

describe('toCostReport', () => {
  const rows = [
    { asset_id: BOILER, asset_name: 'Boiler', month: 1, total: '100.10' },
    { asset_id: BOILER, asset_name: 'Boiler', month: 3, total: '50.20' },
    { asset_id: ROOF, asset_name: 'Roof', month: 3, total: '400' },
    { asset_id: null, asset_name: null, month: 12, total: '0.10' },
  ];

  it('MAINT-10: AC1: the total is the sum of the costs, cents exact', () => {
    const r = toCostReport(rows, 2026, 'EUR');
    expect(r.total).toBe(550.4);
    expect(r).toMatchObject({ year: 2026, currency: 'EUR' });
  });

  it('MAINT-10: by_asset has one row per asset, largest first, and the no-asset row has an empty name', () => {
    const r = toCostReport(rows, 2026, 'EUR');
    expect(r.by_asset).toEqual([
      { asset_id: ROOF, asset_name: 'Roof', total: 400 },
      { asset_id: BOILER, asset_name: 'Boiler', total: 150.3 },
      { asset_id: null, asset_name: '', total: 0.1 },
    ]);
  });

  it('MAINT-10: by_month always has twelve months, zero where nothing was spent', () => {
    const r = toCostReport(rows, 2026, 'EUR');
    expect(r.by_month).toHaveLength(12);
    expect(r.by_month[0]).toEqual({ month: 1, total: 100.1 });
    expect(r.by_month[2]).toEqual({ month: 3, total: 450.2 });
    expect(r.by_month[1]).toEqual({ month: 2, total: 0 });
    expect(r.by_month[11]).toEqual({ month: 12, total: 0.1 });
  });

  it('MAINT-10: no logs gives a zero report', () => {
    const r = toCostReport([], 2026, 'EUR');
    expect(r).toMatchObject({ total: 0, by_asset: [] });
    expect(r.by_month.every((m) => m.total === 0)).toBe(true);
  });
});

function fakeClient(...answers: Array<Array<Record<string, unknown>>>) {
  const queries: Array<{ text: string; values?: unknown[] }> = [];
  return {
    queries,
    query: vi.fn(async (text: string, values?: unknown[]) => {
      queries.push({ text, values });
      return { rows: answers.shift() ?? [] };
    }),
  };
}

describe('loadCostReport', () => {
  it('MAINT-10: AC2: the asset filter is passed to the query', async () => {
    const client = fakeClient([{ currency: 'USD', enabled: true }], [{ asset_id: BOILER, asset_name: 'Boiler', month: 2, total: '10' }]);
    const r = await loadCostReport(client, HOME, 2026, BOILER);
    expect(client.queries[1]?.values).toEqual([HOME, 2026, BOILER]);
    expect(client.queries[1]?.text).toContain('l.asset_id = $3::uuid');
    expect(r).toMatchObject({ currency: 'USD', total: 10 });
  });

  it('MAINT-10: no household row is 403 and no log is read', async () => {
    const client = fakeClient([]);
    await expect(loadCostReport(client, HOME, 2026, null)).rejects.toMatchObject({ status: 403, code: 'forbidden' });
    expect(client.queries).toHaveLength(1);
  });

  it('MAINT-10: maintenance off is module_disabled and no log is read', async () => {
    const client = fakeClient([{ currency: 'EUR', enabled: false }]);
    await expect(loadCostReport(client, HOME, 2026, null)).rejects.toMatchObject({ status: 403, code: 'module_disabled' });
    expect(client.queries).toHaveLength(1);
  });
});

describe('GET /reports/maintenance-costs', () => {
  const get = (qs: string, auth = true) =>
    new Request(`http://x/reports/maintenance-costs?${qs}`, { headers: auth ? { authorization: 'Bearer t' } : {} });
  beforeEach(() => vi.mocked(withUser).mockReset());

  it('MAINT-10: AC3: no JWT is 401 and never touches the DB', async () => {
    expect((await handler(get(`household_id=${HOME}`, false))).status).toBe(401);
    expect(withUser).not.toHaveBeenCalled();
  });

  it.each([[''], ['household_id=nope'], [`household_id=${HOME}&year=26`], [`household_id=${HOME}&year=abcd`], [`household_id=${HOME}&year=1800`],
    [`household_id=${HOME}&asset_id=nope`]])('rejects query "%s" with 400 validation', async (qs) => {
    const res = await handler(get(qs));
    expect(res.status).toBe(400);
    expect(await errCode(res)).toBe('validation');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('MAINT-10: only GET is allowed', async () => {
    expect((await handler(new Request('http://x/reports/maintenance-costs', { method: 'POST', headers: { authorization: 'Bearer t' } }))).status).toBe(405);
  });

  it('MAINT-10: a valid call returns the report', async () => {
    vi.mocked(withUser).mockResolvedValue({ year: 2026 } as never);
    const res = await handler(get(`household_id=${HOME}&year=2026&asset_id=${BOILER}`));
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ year: 2026 });
  });
});
