import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { Notification, SyncPullResponse, SyncPushResponse } from '@abodenestly/contract';
import { createDevServer } from '../scripts/dev-server.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let bob: User;
let home: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `pant16sync-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
  });
  if (!res.ok) throw new Error(`signup failed: ${res.status} ${await res.text()}`);
  const body = (await res.json()) as { access_token: string; user: { id: string } };
  return { token: body.access_token, id: body.user.id };
}

const call = (method: string, path: string, token: string, body?: unknown) =>
  fetch(`${baseUrl}${path}`, {
    method,
    headers: { 'content-type': 'application/json', authorization: `Bearer ${token}` },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

const readAt = (rowId: string, data: Record<string, unknown>) => ({
  id: crypto.randomUUID(),
  table: 'notification',
  op: 'upsert' as const,
  row_id: rowId,
  data,
  client_ts: new Date().toISOString(),
});

const push = async (user: User, mutations: unknown[]) => {
  const res = await call('POST', '/sync', user.token, { household_id: home, mutations });
  expect(res.status).toBe(200);
  return (await res.json()) as SyncPushResponse;
};

const pullInbox = async (user: User) => {
  const res = await call('GET', `/sync?household_id=${home}`, user.token);
  expect(res.status).toBe(200);
  return (((await res.json()) as SyncPullResponse).changes.notification ?? []) as Notification[];
};

const seed = async (userId: string) =>
  (
    await admin.query(
      `insert into notification (household_id, user_id, type, title, body, data) values ($1, $2, 'eat_soon', 'Eat soon', 'Milk', '{"pantry_item_id":"x"}') returning id`,
      [home, userId],
    )
  ).rows[0].id as string;

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  home = ((await (await call('POST', '/households', alice.token, { name: 'Home' })).json()) as { id: string }).id;
  await admin.query("insert into member (household_id, user_id, role) values ($1, $2, 'member')", [home, bob.id]);
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('notification inbox sync (PANT-16-sync)', () => {
  it('PANT-16: a member pulls their own notices only, with the data the push carried', async () => {
    const mine = await seed(alice.id);
    const theirs = await seed(bob.id);
    const rows = await pullInbox(alice);
    expect(rows.map((r) => r.id)).toContain(mine);
    expect(rows.map((r) => r.id)).not.toContain(theirs);
    expect(rows.find((r) => r.id === mine)).toMatchObject({ type: 'eat_soon', read_at: null, data: { pantry_item_id: 'x' } });
    expect(typeof rows.find((r) => r.id === mine)!.sync_seq).toBe('number');
    expect((await pullInbox(bob)).map((r) => r.id)).toContain(theirs);
  });

  it('PANT-16: marking read through a read_at upsert sets the column and the row is pulled again', async () => {
    const id = await seed(alice.id);
    const before = (await pullInbox(alice)).find((r) => r.id === id)!;
    const m = readAt(id, { read_at: '2026-12-09T08:00:00.000Z' });
    expect(await push(alice, [m])).toEqual({ applied: [m.id], rejected: [] });
    const after = (await pullInbox(alice)).find((r) => r.id === id)!;
    expect(after.read_at).not.toBeNull();
    expect(after.sync_seq).toBeGreaterThan(before.sync_seq);
  });

  it('PANT-16: another member cannot mark a notice read, and no other column can be pushed', async () => {
    const id = await seed(bob.id);
    const foreign = readAt(id, { read_at: '2026-12-09T08:00:00.000Z' });
    const retitle = readAt(id, { title: 'changed' });
    const res = await push(alice, [foreign, retitle]);
    expect(res.applied).toEqual([]);
    expect(res.rejected.map((r) => r.id).sort()).toEqual([foreign.id, retitle.id].sort());
    const row = (await admin.query('select read_at, title from notification where id = $1', [id])).rows[0];
    expect(row).toEqual({ read_at: null, title: 'Eat soon' });
  });
});
