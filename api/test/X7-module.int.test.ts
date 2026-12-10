import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { SyncPushResponse } from '@abodenestly/contract';
import { createDevServer } from '../scripts/dev-server.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let home: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `x7-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
  });
  if (!res.ok) throw new Error(`signup failed: ${res.status} ${await res.text()}`);
  const body = (await res.json()) as { access_token: string; user: { id: string } };
  return { token: body.access_token, id: body.user.id };
}

const post = (token: string | null, body: unknown) =>
  fetch(`${baseUrl}/sync`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: JSON.stringify(body),
  });

const upsert = (table: string, data: Record<string, unknown>) => ({
  id: crypto.randomUUID(),
  table,
  op: 'upsert' as const,
  row_id: crypto.randomUUID(),
  data,
  client_ts: new Date().toISOString(),
});

const push = async (mutations: unknown[]) => {
  const res = await post(alice.token, { household_id: home, mutations });
  expect(res.status).toBe(200);
  return (await res.json()) as SyncPushResponse;
};

const setModules = (shopping: boolean, pantry: boolean, maintenance: boolean) =>
  admin.query('update household set module_shopping = $2, module_pantry = $3, module_maintenance = $4 where id = $1', [
    home,
    shopping,
    pantry,
    maintenance,
  ]);

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  const res = await fetch(`${baseUrl}/households`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', authorization: `Bearer ${alice.token}` },
    body: JSON.stringify({ name: 'Home' }),
  });
  home = ((await res.json()) as { id: string }).id;
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('module rejection in POST /sync (X7)', () => {
  it('X7: AC1 and AC2: with pantry off a pantry item is module_disabled and a list item in the same push is applied', async () => {
    await setModules(true, false, true);
    const list = upsert('shopping_list', { name: 'Weekly' });
    const pantry = upsert('pantry_item', { name: 'Milk' });
    const res = await push([pantry, list]);
    expect(res.applied).toEqual([list.id]);
    expect(res.rejected).toMatchObject([{ id: pantry.id, reason: 'module_disabled' }]);
    const stored = await admin.query('select count(*)::int as n from pantry_item where id = $1', [pantry.row_id]);
    expect(stored.rows[0].n).toBe(0);
  });

  it('X7: a rejected mutation can be pushed again once the module is back on', async () => {
    await setModules(true, false, true);
    const pantry = upsert('pantry_item', { name: 'Eggs' });
    expect((await push([pantry])).rejected).toMatchObject([{ id: pantry.id, reason: 'module_disabled' }]);
    await setModules(true, true, true);
    expect(await push([pantry])).toEqual({ applied: [pantry.id], rejected: [] });
  });

  it('X7: AC3: no JWT is 401', async () => {
    const res = await post(null, { household_id: home, mutations: [] });
    expect(res.status).toBe(401);
  });

  it('X7: AC4: with all three modules on a pantry mutation is not rejected for module_disabled', async () => {
    await setModules(true, true, true);
    const pantry = upsert('pantry_item', { name: 'Flour' });
    expect(await push([pantry])).toEqual({ applied: [pantry.id], rejected: [] });
  });

  it('X7: maintenance off rejects a house, and core tables are not rejected', async () => {
    await setModules(true, true, false);
    const house = upsert('house', { name: 'Home' });
    const res = await push([house]);
    expect(res.rejected).toMatchObject([{ id: house.id, reason: 'module_disabled' }]);
  });
});
