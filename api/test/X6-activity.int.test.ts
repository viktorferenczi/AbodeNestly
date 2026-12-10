import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { SyncPushResponse } from '@abodenestly/contract';
import { createDevServer } from '../scripts/dev-server.ts';
import { withUser } from '../_lib/db.ts';
import { recordTaskDone } from '../_lib/activity.ts';

type User = { token: string; id: string; email: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let home: string;

async function signUp(): Promise<User> {
  const email = `x6-${crypto.randomUUID()}@example.com`;
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email, password: crypto.randomUUID() }),
  });
  if (!res.ok) throw new Error(`signup failed: ${res.status} ${await res.text()}`);
  const body = (await res.json()) as { access_token: string; user: { id: string } };
  return { token: body.access_token, id: body.user.id, email };
}

const call = (method: string, path: string, token: string, body?: unknown) =>
  fetch(`${baseUrl}${path}`, {
    method,
    headers: { 'content-type': 'application/json', authorization: `Bearer ${token}` },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

const mutation = (table: string, op: 'upsert' | 'delta', rowId: string, data: Record<string, unknown>) => ({
  id: crypto.randomUUID(),
  table,
  op,
  row_id: rowId,
  data,
  client_ts: new Date().toISOString(),
});

const push = async (mutations: unknown[]) => {
  const res = await call('POST', '/sync', alice.token, { household_id: home, mutations });
  expect(res.status).toBe(200);
  const body = (await res.json()) as SyncPushResponse;
  expect(body.rejected).toEqual([]);
  return body;
};

const feed = async (entityId: string) =>
  (await admin.query('select actor_id, module, entity, action, summary from activity where household_id = $1 and entity_id = $2 order by created_at', [home, entityId])).rows;

const name = (u: User) => u.email.split('@')[0];

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  home = ((await (await call('POST', '/households', alice.token, { name: 'Home' })).json()) as { id: string }).id;
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('activity feed writer (X6)', () => {
  it('X6: AC1: checking off a list item writes a row naming the actor and the item, once', async () => {
    const list = crypto.randomUUID();
    const item = crypto.randomUUID();
    await push([mutation('shopping_list', 'upsert', list, { name: 'Weekly' }), mutation('list_item', 'upsert', item, { list_id: list, name: 'Milk' })]);
    expect(await feed(item)).toEqual([]);
    await push([mutation('list_item', 'upsert', item, { checked: true })]);
    await push([mutation('list_item', 'upsert', item, { checked: true })]);
    expect(await feed(item)).toEqual([
      { actor_id: alice.id, module: 'shopping', entity: 'list_item', action: 'checked', summary: `${name(alice)} checked off Milk` },
    ]);
  });

  it('X6: AC2: using and adding pantry food write rows', async () => {
    const item = crypto.randomUUID();
    await push([mutation('pantry_item', 'upsert', item, { name: 'Flour' })]);
    await push([mutation('pantry_item', 'delta', item, { field: 'quantity', delta: -1, reason: 'used' })]);
    await push([mutation('pantry_item', 'delta', item, { field: 'quantity', delta: 2, reason: 'added' })]);
    expect((await feed(item)).map((r) => [r.module, r.action, r.summary])).toEqual([
      ['pantry', 'added', `${name(alice)} added Flour`],
      ['pantry', 'used', `${name(alice)} used Flour`],
      ['pantry', 'added', `${name(alice)} added Flour`],
    ]);
  });

  it('X6: AC3: finishing a task writes a done row', async () => {
    const task = crypto.randomUUID();
    await admin.query("insert into maint_task (id, household_id, title) values ($1, $2, 'Clean gutters')", [task, home]);
    await withUser({ sub: alice.id, role: 'authenticated' }, (c) => recordTaskDone(c, home, task));
    expect((await feed(task)).map((r) => [r.module, r.action, r.summary])).toEqual([
      ['maintenance', 'done', `${name(alice)} finished Clean gutters`],
    ]);
  });

  it('X6: AC4: accepting an invite writes a joined row, and accepting again does not', async () => {
    const bob = await signUp();
    const { code } = (await (await call('POST', `/households/${home}/invites`, alice.token, {})).json()) as { code: string };
    expect((await call('POST', `/invites/${code}/accept`, bob.token)).status).toBe(200);
    expect((await call('POST', `/invites/${code}/accept`, bob.token)).status).toBe(200);
    expect((await feed(bob.id)).map((r) => [r.module, r.action, r.summary])).toEqual([
      ['core', 'joined', `${name(bob)} joined the household`],
    ]);
  });
});
