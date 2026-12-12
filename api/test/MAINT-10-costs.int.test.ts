import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { CostReport } from '@abodenestly/contract';
import { createDevServer } from '../scripts/dev-server.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let bob: User;
let aliceHome: string;
let bobHome: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `m10-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
  });
  if (!res.ok) throw new Error(`signup failed: ${res.status} ${await res.text()}`);
  const body = (await res.json()) as { access_token: string; user: { id: string } };
  return { token: body.access_token, id: body.user.id };
}

const call = (method: string, path: string, token: string | null, body?: unknown) =>
  fetch(`${baseUrl}${path}`, {
    method,
    headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

const createHousehold = async (user: User, name: string) =>
  ((await (await call('POST', '/households', user.token, { name })).json()) as { id: string }).id;

let boiler: string;
let roof: string;

async function seedAsset(household: string, name: string) {
  const { rows } = await admin.query('insert into asset (household_id, name) values ($1, $2) returning id', [household, name]);
  return rows[0].id as string;
}
const seedLog = (household: string, asset: string | null, doneAt: string, cost: number | null) =>
  admin.query('insert into maint_log (household_id, asset_id, done_at, cost) values ($1, $2, $3, $4)', [household, asset, doneAt, cost]);

const report = (token: string | null, query: string) => call('GET', `/reports/maintenance-costs?${query}`, token);

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  aliceHome = await createHousehold(alice, 'Alice home');
  bobHome = await createHousehold(bob, 'Bob home');
  await admin.query('update household set module_maintenance = true where id = any($1)', [[aliceHome, bobHome]]);
  boiler = await seedAsset(aliceHome, 'Boiler');
  roof = await seedAsset(aliceHome, 'Roof');
  await seedLog(aliceHome, boiler, '2026-01-10', 100.1);
  await seedLog(aliceHome, boiler, '2026-03-05', 50.2);
  await seedLog(aliceHome, roof, '2026-03-20', 400);
  await seedLog(aliceHome, null, '2026-12-31', 0.1);
  await seedLog(aliceHome, boiler, '2025-12-31', 999);
  await seedLog(aliceHome, boiler, '2026-06-01', null);
  await seedLog(bobHome, null, '2026-02-02', 77);
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('GET /reports/maintenance-costs (MAINT-10-api)', () => {
  it('MAINT-10: AC1: the total of a year equals the sum of its costs, split per asset and month', async () => {
    const res = await report(alice.token, `household_id=${aliceHome}&year=2026`);
    expect(res.status).toBe(200);
    const body = (await res.json()) as CostReport;
    expect(body).toMatchObject({ year: 2026, total: 550.4, currency: 'EUR' });
    expect(body.by_asset.map((a) => [a.asset_name, a.total])).toEqual([['Roof', 400], ['Boiler', 150.3], ['', 0.1]]);
    expect(body.by_month).toHaveLength(12);
    expect(body.by_month[2]).toEqual({ month: 3, total: 450.2 });
  });

  it('MAINT-10: AC2: an asset filter counts only that asset', async () => {
    const res = await report(alice.token, `household_id=${aliceHome}&year=2026&asset_id=${boiler}`);
    const body = (await res.json()) as CostReport;
    expect(body.total).toBe(150.3);
    expect(body.by_asset).toEqual([{ asset_id: boiler, asset_name: 'Boiler', total: 150.3 }]);
  });

  it('MAINT-10: the year defaults to the current one', async () => {
    const body = (await (await report(alice.token, `household_id=${aliceHome}`)).json()) as CostReport;
    expect(body.year).toBe(new Date().getUTCFullYear());
  });

  it('MAINT-10: AC3: no JWT is 401', async () => {
    expect((await report(null, `household_id=${aliceHome}`)).status).toBe(401);
  });

  it("MAINT-10: another household's report is 403, never Alice's numbers", async () => {
    const res = await report(bob.token, `household_id=${aliceHome}&year=2026`);
    expect(res.status).toBe(403);
  });

  it('MAINT-10: maintenance off is module_disabled', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    await admin.query('update household set module_maintenance = false where id = $1', [home]);
    const res = await report(carol.token, `household_id=${home}&year=2026`);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
  });
});
