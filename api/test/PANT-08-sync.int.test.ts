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
    body: JSON.stringify({ email: `pant08-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

describe('PANT-08 category sync', () => {
  it('stores a category pushed by a member and pulls it back', async () => {
    const rowId = crypto.randomUUID();
    const m = upsert('category', rowId, { name: 'Leftovers', default_shelf_days: 7 });
    const res = await push(alice.token, aliceHome, [m]);
    expect(res.applied).toEqual([m.id]);
    expect(res.rejected).toEqual([]);
    const row = (await admin.query('select name, default_shelf_days from category where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ name: 'Leftovers', default_shelf_days: 7 });
    const pulled = (await pull(alice.token, aliceHome)).changes.category as Array<{ id: string; name: string; default_shelf_days: number | null }>;
    expect(pulled.find((r) => r.id === rowId)).toMatchObject({ name: 'Leftovers', default_shelf_days: 7 });
  });

  it('pulls the default categories that create_household seeded', async () => {
    const pulled = (await pull(alice.token, aliceHome)).changes.category as Array<{ name: string; default_shelf_days: number | null }>;
    const dairy = pulled.find((r) => r.name === 'Dairy');
    const dry = pulled.find((r) => r.name === 'Dry goods');
    expect(dairy?.default_shelf_days).toBe(7);
    expect(dry?.default_shelf_days).toBeNull();
  });

  it('stores a null shelf life and clears one with a later upsert', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('category', rowId, { name: 'Spices', default_shelf_days: null })]);
    let row = (await admin.query('select default_shelf_days from category where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ default_shelf_days: null });
    await push(alice.token, aliceHome, [upsert('category', rowId, { name: 'Spices', default_shelf_days: 30 })]);
    const res = await push(alice.token, aliceHome, [upsert('category', rowId, { name: 'Spices', default_shelf_days: null })]);
    expect(res.rejected).toEqual([]);
    row = (await admin.query('select default_shelf_days from category where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ default_shelf_days: null });
  });

  it('rejects a column outside the allow-list and a shelf life outside 1..3650 as validation', async () => {
    const unknown = upsert('category', crypto.randomUUID(), { name: 'Odd', kind: 'fridge' });
    const zero = upsert('category', crypto.randomUUID(), { name: 'Zero', default_shelf_days: 0 });
    const blank = upsert('category', crypto.randomUUID(), { name: '  ' });
    const res = await push(alice.token, aliceHome, [unknown, zero, blank]);
    expect(res.applied).toEqual([]);
    expect(res.rejected).toMatchObject([
      { id: unknown.id, reason: 'validation' },
      { id: zero.id, reason: 'validation' },
      { id: blank.id, reason: 'validation' },
    ]);
  });

  it('soft-deletes a category and keeps it in the pull', async () => {
    const rowId = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('category', rowId, { name: 'Temp', default_shelf_days: 2 })]);
    const del = { id: crypto.randomUUID(), table: 'category' as const, op: 'delete' as const, row_id: rowId, client_ts: new Date().toISOString() };
    const res = await push(alice.token, aliceHome, [del]);
    expect(res.rejected).toEqual([]);
    const pulled = (await pull(alice.token, aliceHome)).changes.category as Array<{ id: string; deleted_at: string | null }>;
    expect(pulled.find((r) => r.id === rowId)?.deleted_at).not.toBeNull();
  });

  it('keeps a category out of another household: no pull, and an upsert onto its id is rls_denied', async () => {
    const bob = await signUp();
    const bobHome = await createHousehold(bob);
    const rowId = crypto.randomUUID();
    await push(bob.token, bobHome, [upsert('category', rowId, { name: 'Bob only', default_shelf_days: 5 })]);
    const pulled = (await pull(alice.token, aliceHome)).changes.category as Array<{ id: string }>;
    expect(pulled.some((r) => r.id === rowId)).toBe(false);
    const hijack = upsert('category', rowId, { name: 'Hijack', default_shelf_days: 1 });
    const res = await push(alice.token, aliceHome, [hijack]);
    expect(res.applied).toEqual([]);
    expect(res.rejected).toMatchObject([{ id: hijack.id, reason: 'rls_denied' }]);
    const row = (await admin.query('select household_id, name from category where id = $1', [rowId])).rows[0];
    expect(row).toEqual({ household_id: bobHome, name: 'Bob only' });
  });

  it('accepts a pantry_item pointing at a category of its household and rejects another household\'s', async () => {
    const bob = await signUp();
    const bobHome = await createHousehold(bob);
    const mine = crypto.randomUUID();
    const theirs = crypto.randomUUID();
    await push(alice.token, aliceHome, [upsert('category', mine, { name: 'Mine', default_shelf_days: 3 })]);
    await push(bob.token, bobHome, [upsert('category', theirs, { name: 'Theirs', default_shelf_days: 3 })]);
    const ok = upsert('pantry_item', crypto.randomUUID(), { name: 'Ham', category_id: mine });
    const bad = upsert('pantry_item', crypto.randomUUID(), { name: 'Salami', category_id: theirs });
    const res = await push(alice.token, aliceHome, [ok, bad]);
    expect(res.applied).toEqual([ok.id]);
    expect(res.rejected).toMatchObject([{ id: bad.id, reason: 'validation' }]);
  });
});
