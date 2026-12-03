import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { UsageStat } from '@abodenestly/contract';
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
    body: JSON.stringify({ email: `pant11-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

// The service connection writes fixtures directly: backdated movements cannot come through /sync,
// which stamps `created_at` itself.
async function seedItem(household: string, name: string): Promise<string> {
  const { rows } = await admin.query(
    'insert into pantry_item (household_id, name, quantity) values ($1, $2, 0) returning id',
    [household, name],
  );
  return rows[0].id as string;
}

async function seedMovement(household: string, item: string, delta: number, reason: string, daysAgo: number) {
  await admin.query(
    `insert into pantry_movement (household_id, pantry_item_id, delta, reason, created_at)
     values ($1, $2, $3, $4, now() - ($5 || ' days')::interval)`,
    [household, item, delta, reason, String(daysAgo)],
  );
}

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  aliceHome = await createHousehold(alice, 'Alice home');
  bobHome = await createHousehold(bob, 'Bob home');
  await admin.query('update household set module_pantry = true where id = any($1)', [[aliceHome, bobHome]]);
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('GET /pantry/usage (PANT-11-api)', () => {
  it('PANT-11: AC1: movements over two weeks give the weekly average per item', async () => {
    const milk = await seedItem(aliceHome, 'Milk');
    await seedMovement(aliceHome, milk, 10, 'added', 14);
    await seedMovement(aliceHome, milk, -2, 'used', 14);
    await seedMovement(aliceHome, milk, -3, 'used', 3);
    // Not consumption: a discard and a correction.
    await seedMovement(aliceHome, milk, -1, 'discarded', 2);
    await seedMovement(aliceHome, milk, 1, 'adjusted', 1);

    const res = await call('GET', `/pantry/usage?household_id=${aliceHome}`, alice.token);
    expect(res.status).toBe(200);
    const stats = (await res.json()) as UsageStat[];
    const milkStat = stats.find((s) => s.name_key === 'milk');
    // 5 used since the first movement 14 days ago (a hair over, as the clock moved on): about 2.5 a week.
    expect(milkStat?.per_week).toBeGreaterThan(2.4);
    expect(milkStat?.per_week).toBeLessThanOrEqual(2.5);
    expect(milkStat?.last_restocked).toMatch(/^\d{4}-\d{2}-\d{2}$/);
  });

  it('PANT-11: AC2: no JWT is 401', async () => {
    const res = await call('GET', `/pantry/usage?household_id=${aliceHome}`, null);
    expect(res.status).toBe(401);
  });

  it('PANT-11: AC3: another household is 403, an unknown one is 403, and no foreign item ever shows', async () => {
    const bobItem = await seedItem(bobHome, 'Bobs secret jam');
    await seedMovement(bobHome, bobItem, -4, 'used', 5);

    expect((await call('GET', `/pantry/usage?household_id=${bobHome}`, alice.token)).status).toBe(403);
    expect((await call('GET', `/pantry/usage?household_id=${crypto.randomUUID()}`, alice.token)).status).toBe(403);
    const own = (await (await call('GET', `/pantry/usage?household_id=${aliceHome}`, alice.token)).json()) as UsageStat[];
    expect(own.map((s) => s.name_key)).not.toContain('bobs secret jam');
  });

  it('PANT-11: pantry off is module_disabled', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    await admin.query('update household set module_pantry = false where id = $1', [home]);
    const res = await call('GET', `/pantry/usage?household_id=${home}`, carol.token);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
  });
});
