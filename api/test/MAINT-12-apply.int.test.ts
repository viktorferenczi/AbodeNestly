import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { MaintTask } from '@abodenestly/contract';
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
    body: JSON.stringify({ email: `m12-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

// The service connection writes fixtures directly: the template tables are not in the sync allow-list.
async function seedTemplate(household: string | null, name: string, items: Array<[string, string | null]>, season = 'spring') {
  const { rows } = await admin.query('insert into checklist_template (household_id, name, season) values ($1, $2, $3) returning id', [
    household,
    name,
    season,
  ]);
  const id = rows[0].id as string;
  for (const [title, rrule] of items) {
    await admin.query('insert into checklist_template_item (household_id, template_id, title, rrule) values ($1, $2, $3, $4)', [
      household,
      id,
      title,
      rrule,
    ]);
  }
  return id;
}

const apply = (token: string | null, template: string, body?: unknown) => call('POST', `/templates/${template}/apply`, token, body ?? {});
const taskCount = async (household: string) =>
  (await admin.query('select count(*)::int as n from maint_task where household_id = $1', [household])).rows[0].n as number;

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
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('POST /templates/{id}/apply (MAINT-12-api)', () => {
  it('MAINT-12: AC1: a household template with two items creates two tasks', async () => {
    const tpl = await seedTemplate(aliceHome, 'Spring', [
      ['Clean gutters', 'FREQ=YEARLY'],
      ['Check smoke alarms', null],
    ]);
    const res = await apply(alice.token, tpl);
    expect(res.status).toBe(200);
    const tasks = (await res.json()) as MaintTask[];
    expect(tasks.map((t) => t.title).sort()).toEqual(['Check smoke alarms', 'Clean gutters']);
    for (const t of tasks) {
      expect(t.household_id).toBe(aliceHome);
      expect(t.season).toBe('spring');
      expect(t.next_due).toBeNull();
      expect(typeof t.sync_seq).toBe('number');
    }
    expect(tasks.find((t) => t.title === 'Clean gutters')?.rrule).toBe('FREQ=YEARLY');
    expect(await taskCount(aliceHome)).toBe(2);
  });

  it('MAINT-12: a global template needs a household_id, and then creates the tasks there', async () => {
    const tpl = await seedTemplate(null, 'Global autumn', [['Drain outdoor taps', null]], 'autumn');
    const missing = await apply(bob.token, tpl);
    expect(missing.status).toBe(400);
    expect(((await missing.json()) as { error: { code: string } }).error.code).toBe('validation');
    const res = await apply(bob.token, tpl, { household_id: bobHome });
    expect(res.status).toBe(200);
    const tasks = (await res.json()) as MaintTask[];
    expect(tasks).toHaveLength(1);
    expect(tasks[0]).toMatchObject({ household_id: bobHome, title: 'Drain outdoor taps', season: 'autumn' });
  });

  it('MAINT-12: AC2: no JWT is 401 and no task is created', async () => {
    const tpl = await seedTemplate(aliceHome, 'No auth', [['Never', null]]);
    const before = await taskCount(aliceHome);
    expect((await apply(null, tpl)).status).toBe(401);
    expect(await taskCount(aliceHome)).toBe(before);
  });

  it('MAINT-12: AC3: an unknown template is 404 and no task is created', async () => {
    const before = await taskCount(aliceHome);
    const res = await apply(alice.token, crypto.randomUUID());
    expect(res.status).toBe(404);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('not_found');
    expect(await taskCount(aliceHome)).toBe(before);
  });

  it("MAINT-12: another household's template is 404 for a non-member, and a global one cannot target their household", async () => {
    const before = await taskCount(bobHome);
    const tpl = await seedTemplate(aliceHome, 'Alice only', [['Secret', null]]);
    expect((await apply(bob.token, tpl)).status).toBe(404);
    const global = await seedTemplate(null, 'Global', [['Shared', null]]);
    expect((await apply(bob.token, global, { household_id: aliceHome })).status).toBe(404);
    expect(await taskCount(bobHome)).toBe(before);
  });

  it('MAINT-12: maintenance off is module_disabled and no task is created', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    const tpl = await seedTemplate(home, 'Off', [['Nothing', null]]);
    await admin.query('update household set module_maintenance = false where id = $1', [home]);
    const res = await apply(carol.token, tpl);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
    expect(await taskCount(home)).toBe(0);
  });
});
