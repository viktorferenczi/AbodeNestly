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
    body: JSON.stringify({ email: `pant02-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

const push = async (token: string, household: string, mutations: unknown[]) => {
  const res = await call('POST', '/sync', token, { household_id: household, mutations });
  expect(res.status).toBe(200);
  return (await res.json()) as SyncPushResponse;
};

const pull = async (token: string, household: string, query = '') => {
  const res = await call('GET', `/sync?household_id=${household}${query}`, token);
  expect(res.status).toBe(200);
  return (await res.json()) as SyncPullResponse;
};

const createHousehold = async (user: User) =>
  ((await (await call('POST', '/households', user.token, { name: 'Home' })).json()) as { id: string }).id;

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

describe('PANT-02 pantry_item sync', () => {
  it('stores an item pushed by a member and pulls it back with its default quantity', async () => {
    const rowId = crypto.randomUUID();
    const m = upsert('pantry_item', rowId, {
      name: 'Rice', unit: 'kg', added_at: '2026-11-01', expires_at: '2027-01-01', note: 'basmati', auto_add: false,
    });
    const res = await push(alice.token, aliceHome, [m]);
    expect(res.applied).toEqual([m.id]);
    expect(res.rejected).toEqual([]);
    const row = (await admin.query('select name, quantity::float8 as quantity, auto_add from pantry_item where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ name: 'Rice', quantity: 1, auto_add: false });
    const pulled = (await pull(alice.token, aliceHome)).changes.pantry_item as Array<{ id: string; quantity: unknown }>;
    expect(pulled.find((r) => r.id === rowId)).toMatchObject({ quantity: expect.anything() });
    expect(Number(pulled.find((r) => r.id === rowId)!.quantity)).toBe(1);
  });

  it('rejects a push that names quantity and leaves the stored quantity alone', async () => {
    const rowId = crypto.randomUUID();
    const create = upsert('pantry_item', rowId, { name: 'Tea' });
    const bad = upsert('pantry_item', rowId, { name: 'Tea', quantity: 99 });
    const res = await push(alice.token, aliceHome, [create, bad]);
    expect(res.applied).toEqual([create.id]);
    expect(res.rejected).toMatchObject([{ id: bad.id, reason: 'validation' }]);
    const row = (await admin.query('select quantity::float8 as quantity from pantry_item where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ quantity: 1 });
  });

  it('updates other fields of an existing item through the upsert merge', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Jam' })]);
    const res = await push(alice.token, aliceHome, [upsert('pantry_item', rowId, { name: 'Jam', note: 'plum', expires_at: '2027-02-01' })]);
    expect(res.rejected).toEqual([]);
    const row = (await admin.query('select note, expires_at::text as expires_at from pantry_item where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ note: 'plum', expires_at: '2027-02-01' });
  });

  it('rejects a blank name as validation', async () => {
    const bad = upsert('pantry_item', crypto.randomUUID(), { name: '  ' });
    const res = await push(alice.token, aliceHome, [bad]);
    expect(res.rejected).toMatchObject([{ id: bad.id, reason: 'validation' }]);
  });
});
