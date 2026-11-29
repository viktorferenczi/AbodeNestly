import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { SyncPullResponse, SyncPushResponse } from '@abodenestly/contract';
import { createDevServer } from '../scripts/dev-server.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let aliceHome: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `pant03-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

const upsert = (table: string, rowId: string, data: Record<string, unknown>, mutationId = crypto.randomUUID()) => ({
  id: mutationId,
  table,
  op: 'upsert' as const,
  row_id: rowId,
  data,
  client_ts: new Date().toISOString(),
});

const delta = (rowId: string, d: number, reason: string, mutationId = crypto.randomUUID()) => ({
  id: mutationId,
  table: 'pantry_item',
  op: 'delta' as const,
  row_id: rowId,
  data: { field: 'quantity', delta: d, reason },
  client_ts: new Date().toISOString(),
});

const push = async (token: string, household: string, mutations: unknown[]) => {
  const res = await call('POST', '/sync', token, { household_id: household, mutations });
  expect(res.status).toBe(200);
  return (await res.json()) as SyncPushResponse;
};

const pull = async (token: string, household: string) => {
  const res = await call('GET', `/sync?household_id=${household}`, token);
  expect(res.status).toBe(200);
  return (await res.json()) as SyncPullResponse;
};

const createHousehold = async (user: User) =>
  ((await (await call('POST', '/households', user.token, { name: 'Home' })).json()) as { id: string }).id;

const quantity = async (rowId: string) =>
  (await admin.query('select quantity::float8 as quantity from pantry_item where id = $1', [rowId])).rows[0].quantity as number;

const movements = async (rowId: string) =>
  (
    await admin.query(
      'select id, delta::float8 as delta, reason, actor_id, household_id from pantry_movement where pantry_item_id = $1 order by delta',
      [rowId],
    )
  ).rows as Array<{ id: string; delta: number; reason: string; actor_id: string; household_id: string }>;

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  aliceHome = await createHousehold(alice);
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('PANT-03 pantry quantity delta', () => {
  it('PANT-03: AC1: pushed deltas insert movements, the trigger applies them, and a pull returns both', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Flour' })]);
    const restock = delta(rowId, 3, 'restocked');
    const used = delta(rowId, -1, 'used');
    const res = await push(alice.token, aliceHome, [restock, used]);
    expect(res).toEqual({ applied: [restock.id, used.id], rejected: [] });
    expect(await quantity(rowId)).toBe(3);
    const rows = await movements(rowId);
    expect(rows).toMatchObject([
      { id: used.id, delta: -1, reason: 'used', actor_id: alice.id, household_id: aliceHome },
      { id: restock.id, delta: 3, reason: 'restocked', actor_id: alice.id, household_id: aliceHome },
    ]);
    const changes = (await pull(alice.token, aliceHome)).changes;
    const item = (changes.pantry_item as Array<{ id: string; quantity: unknown }>).find((r) => r.id === rowId)!;
    expect(Number(item.quantity)).toBe(3);
    const pulled = (changes.pantry_movement as Array<{ id: string; reason: string }>).filter((r) => ([restock.id, used.id] as string[]).includes(r.id));
    expect(pulled.map((r) => r.reason).sort()).toEqual(['restocked', 'used']);
  });

  it('PANT-03: AC3: no JWT is 401', async () => {
    const res = await call('POST', '/sync', null, { household_id: aliceHome, mutations: [delta(crypto.randomUUID(), 1, 'added')] });
    expect(res.status).toBe(401);
  });

  it('PANT-03: AC4: the same delta id pushed twice applies once, in one request and across two', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Oats' })]);
    const m = delta(rowId, 2, 'restocked');
    expect(await push(alice.token, aliceHome, [m, m])).toEqual({ applied: [m.id, m.id], rejected: [] });
    expect(await push(alice.token, aliceHome, [m])).toEqual({ applied: [m.id], rejected: [] });
    expect(await movements(rowId)).toHaveLength(1);
    expect(await quantity(rowId)).toBe(3);
  });

  it('PANT-03: rejects a delta on another household\'s item as validation and leaves its quantity alone', async () => {
    const bob = await signUp();
    const bobHome = await createHousehold(bob);
    const rowId = crypto.randomUUID();
    await push(bob.token, bobHome, [upsert('pantry_item', rowId, { name: 'Bob only' })]);
    const m = delta(rowId, 5, 'added');
    const res = await push(alice.token, aliceHome, [m]);
    expect(res.applied).toEqual([]);
    expect(res.rejected).toMatchObject([{ id: m.id, reason: 'validation' }]);
    expect(await quantity(rowId)).toBe(1);
    expect(await movements(rowId)).toEqual([]);
  });

  it('PANT-03: rejects a delta on an item that does not exist as validation', async () => {
    const m = delta(crypto.randomUUID(), 1, 'added');
    const res = await push(alice.token, aliceHome, [m]);
    expect(res.rejected).toMatchObject([{ id: m.id, reason: 'validation' }]);
  });

  it('PANT-03: a zero delta passes the request guard and is rejected as validation by the database check', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Salt' })]);
    const m = delta(rowId, 0, 'adjusted');
    const res = await push(alice.token, aliceHome, [m]);
    expect(res.applied).toEqual([]);
    expect(res.rejected).toMatchObject([{ id: m.id, reason: 'validation' }]);
    expect(await movements(rowId)).toEqual([]);
  });

  it('PANT-03: a malformed delta (field name) fails the whole request with 400', async () => {
    const bad = { ...delta(crypto.randomUUID(), 1, 'added'), data: { field: 'name', delta: 1, reason: 'added' } };
    const res = await call('POST', '/sync', alice.token, { household_id: aliceHome, mutations: [bad] });
    expect(res.status).toBe(400);
  });

  it('PANT-03: rejects a direct upsert to pantry_movement', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Sugar' })]);
    const m = upsert('pantry_movement', crypto.randomUUID(), { pantry_item_id: rowId, delta: 9, reason: 'added' });
    const res = await push(alice.token, aliceHome, [m]);
    expect(res.rejected).toMatchObject([{ id: m.id, reason: 'validation' }]);
    expect(await quantity(rowId)).toBe(1);
  });

  it('PANT-03: a delta on another table is a per-mutation validation rejection, not a 400 for the whole push', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Rice' })]);
    const bad = { ...delta(crypto.randomUUID(), 1, 'added'), table: 'store' };
    const good = delta(rowId, 2, 'restocked');
    const res = await push(alice.token, aliceHome, [bad, good]);
    expect(res.applied).toEqual([good.id]);
    expect(res.rejected).toMatchObject([{ id: bad.id, reason: 'validation' }]);
    expect(await quantity(rowId)).toBe(3);
    expect(await movements(rowId)).toHaveLength(1);
  });

  it('PANT-03: concurrent delta pushes from two members both persist and the quantity is the sum', async () => {
    const carol = await signUp();
    const invite = (await (await call('POST', `/households/${aliceHome}/invites`, alice.token, {})).json()) as { code: string };
    expect((await call('POST', `/invites/${invite.code}/accept`, carol.token)).status).toBe(200);
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Beans' })]);
    const a = delta(rowId, 4, 'restocked');
    const c = delta(rowId, 2, 'added');
    const [ra, rc] = await Promise.all([push(alice.token, aliceHome, [a]), push(carol.token, aliceHome, [c])]);
    expect(ra).toEqual({ applied: [a.id], rejected: [] });
    expect(rc).toEqual({ applied: [c.id], rejected: [] });
    expect((await movements(rowId)).map((r) => r.delta)).toEqual([2, 4]);
    expect(await quantity(rowId)).toBe(7);
  });
});
