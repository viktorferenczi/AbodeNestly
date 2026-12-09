import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { createDevServer } from '../scripts/dev-server.ts';
import { createHandler } from '../internal/cron/deliver-notifications.ts';
import type { PushProvider } from '../_lib/push/index.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let bob: User;
let aliceHome: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `pant16-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

const tokensOf = async (userId: string) =>
  (await admin.query('select platform, token from device_token where user_id = $1 order by token', [userId])).rows as Array<{
    platform: string;
    token: string;
  }>;

const SECRET = 'int-test-secret';
const sentTo: string[] = [];
const fake: PushProvider = {
  send: async (token) => {
    sentTo.push(token);
    return token.startsWith('dead') ? 'gone' : 'ok';
  },
};
const deliver = (secret: string | null) =>
  createHandler(() => ({ ios: fake, android: fake, web: fake }))(
    new Request('http://localhost/internal/cron/deliver-notifications', {
      method: 'POST',
      headers: secret === null ? {} : { 'x-cron-secret': secret },
    }),
  );

const seedNotification = async (userId: string) =>
  (
    await admin.query(
      `insert into notification (household_id, user_id, type, title, body, data) values ($1, $2, 'eat_soon', 'Milk', 'Expires soon', '{}') returning id`,
      [aliceHome, userId],
    )
  ).rows[0].id as string;

beforeAll(async () => {
  process.env.CRON_SECRET = SECRET;
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  aliceHome = ((await (await call('POST', '/households', alice.token, { name: 'Alice home' })).json()) as { id: string }).id;
  // Delivery is global; start from a clean queue so counts are about this file.
  await admin.query('update notification set sent_at = now() where sent_at is null');
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('devices and push delivery (PANT-16-api)', () => {
  it('PANT-16: AC1: POST /devices stores the token for the caller and answers 204; again is an upsert', async () => {
    const res = await call('POST', '/devices', alice.token, { platform: 'ios', token: 'tok-a1' });
    expect(res.status).toBe(204);
    expect(await tokensOf(alice.id)).toEqual([{ platform: 'ios', token: 'tok-a1' }]);
    expect((await call('POST', '/devices', alice.token, { platform: 'android', token: 'tok-a1' })).status).toBe(204);
    expect(await tokensOf(alice.id)).toEqual([{ platform: 'android', token: 'tok-a1' }]);
  });

  it('PANT-16: AC2: no JWT is 401 and nothing is stored', async () => {
    expect((await call('POST', '/devices', null, { platform: 'ios', token: 'tok-anon' })).status).toBe(401);
    expect((await call('DELETE', '/devices/tok-anon', null)).status).toBe(401);
    const { rows } = await admin.query("select 1 from device_token where token = 'tok-anon'");
    expect(rows).toHaveLength(0);
  });

  it('PANT-16: a bad platform, empty token or non-JSON body is 400', async () => {
    expect((await call('POST', '/devices', alice.token, { platform: 'desktop', token: 't' })).status).toBe(400);
    expect((await call('POST', '/devices', alice.token, { platform: 'ios', token: '  ' })).status).toBe(400);
    expect((await call('POST', '/devices', alice.token, { platform: 'ios' })).status).toBe(400);
  });

  it('PANT-16: DELETE /devices/{token} removes only the callers token, and is 204 when absent', async () => {
    await call('POST', '/devices', alice.token, { platform: 'web', token: 'tok-del' });
    expect((await call('DELETE', '/devices/tok-del', bob.token)).status).toBe(204);
    expect((await tokensOf(alice.id)).map((t) => t.token)).toContain('tok-del');
    expect((await call('DELETE', '/devices/tok-del', alice.token)).status).toBe(204);
    expect((await tokensOf(alice.id)).map((t) => t.token)).not.toContain('tok-del');
    expect((await call('DELETE', '/devices/never-existed', alice.token)).status).toBe(204);
  });

  it('PANT-16: a token registered by another account moves to the signed-in user', async () => {
    await call('POST', '/devices', alice.token, { platform: 'ios', token: 'tok-shared' });
    expect((await call('POST', '/devices', bob.token, { platform: 'ios', token: 'tok-shared' })).status).toBe(204);
    expect((await tokensOf(bob.id)).map((t) => t.token)).toContain('tok-shared');
    expect((await tokensOf(alice.id)).map((t) => t.token)).not.toContain('tok-shared');
  });

  it('PANT-16: AC3: a wrong or missing cron secret is 401 and the row stays unsent', async () => {
    const id = await seedNotification(alice.id);
    sentTo.length = 0;
    expect((await deliver('wrong')).status).toBe(401);
    expect((await deliver(null)).status).toBe(401);
    expect(sentTo).toEqual([]);
    expect((await admin.query('select sent_at from notification where id = $1', [id])).rows[0].sent_at).toBeNull();
    await admin.query('update notification set sent_at = now() where id = $1', [id]);
  });

  it('PANT-16: AC4: an unsent eat_soon row with a device token is sent and gets sent_at; a dead token is dropped', async () => {
    await admin.query('delete from device_token where user_id = $1', [alice.id]);
    await call('POST', '/devices', alice.token, { platform: 'ios', token: 'tok-live' });
    await call('POST', '/devices', alice.token, { platform: 'android', token: 'dead-tok' });
    const id = await seedNotification(alice.id);
    sentTo.length = 0;

    const res = await deliver(SECRET);
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ sent: 1 });
    expect(sentTo.sort()).toEqual(['dead-tok', 'tok-live']);
    expect((await admin.query('select sent_at from notification where id = $1', [id])).rows[0].sent_at).not.toBeNull();
    expect((await tokensOf(alice.id)).map((t) => t.token)).toEqual(['tok-live']);

    // A second run has nothing left to send.
    sentTo.length = 0;
    expect(await (await deliver(SECRET)).json()).toEqual({ sent: 0 });
    expect(sentTo).toEqual([]);
  });
});
