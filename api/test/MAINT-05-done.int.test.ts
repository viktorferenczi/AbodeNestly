import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { DoneTaskResponse } from '@abodenestly/contract';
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
    body: JSON.stringify({ email: `m05-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

async function seedTask(household: string, title: string, rrule: string | null, nextDue: string | null) {
  const { rows } = await admin.query('insert into maint_task (household_id, title, rrule, next_due) values ($1, $2, $3, $4) returning id', [
    household,
    title,
    rrule,
    nextDue,
  ]);
  return rows[0].id as string;
}

const done = (token: string | null, task: string, body: unknown) => call('POST', `/tasks/${task}/done`, token, body);
const logCount = async (task: string) =>
  (await admin.query('select count(*)::int as n from maint_log where task_id = $1', [task])).rows[0].n as number;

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

describe('POST /tasks/{id}/done (MAINT-05-api)', () => {
  it('MAINT-05: AC1: a recurring task gets a log and next_due moves by the rule', async () => {
    const task = await seedTask(aliceHome, 'Service boiler', 'FREQ=MONTHLY', '2026-12-15');
    const res = await done(alice.token, task, { done_at: '2026-12-15', cost: 129.5, notes: 'New filter' });
    expect(res.status).toBe(200);
    const body = (await res.json()) as DoneTaskResponse;
    expect(body.log).toMatchObject({ task_id: task, household_id: aliceHome, done_at: '2026-12-15', cost: 129.5, notes: 'New filter', done_by: alice.id });
    expect(body.task).toMatchObject({ id: task, next_due: '2027-01-15' });
    expect(await logCount(task)).toBe(1);
    const stored = await admin.query('select next_due::text as d from maint_task where id = $1', [task]);
    expect(stored.rows[0].d).toBe('2027-01-15');
    const activity = await admin.query("select summary from activity where entity_id = $1 and action = 'done'", [task]);
    expect(activity.rows).toHaveLength(1);
  });

  it('MAINT-05: AC2: a one-off task gets a log and next_due stays', async () => {
    const task = await seedTask(aliceHome, 'Paint fence', null, '2026-12-20');
    const res = await done(alice.token, task, { done_at: '2026-12-11' });
    expect(res.status).toBe(200);
    expect(((await res.json()) as DoneTaskResponse).task.next_due).toBe('2026-12-20');
    const stored = await admin.query('select next_due::text as d from maint_task where id = $1', [task]);
    expect(stored.rows[0].d).toBe('2026-12-20');
    expect(await logCount(task)).toBe(1);
  });

  it('MAINT-05: AC3: no JWT is 401 and no log is written', async () => {
    const task = await seedTask(aliceHome, 'No auth', null, null);
    expect((await done(null, task, { done_at: '2026-12-11' })).status).toBe(401);
    expect(await logCount(task)).toBe(0);
  });

  it('MAINT-05: AC4: a done date that is not a date is 400 and no log is written', async () => {
    const task = await seedTask(aliceHome, 'Bad date', 'FREQ=WEEKLY', '2026-12-15');
    for (const done_at of ['yesterday', '2026-02-30', '2026-12-11T10:00:00Z']) {
      const res = await done(alice.token, task, { done_at });
      expect(res.status).toBe(400);
      expect(((await res.json()) as { error: { code: string } }).error.code).toBe('validation');
    }
    expect(await logCount(task)).toBe(0);
  });

  it("MAINT-05: another household's task is 404, and a done_by outside the household is 400", async () => {
    const task = await seedTask(aliceHome, 'Alice only', null, null);
    expect((await done(bob.token, task, { done_at: '2026-12-11' })).status).toBe(404);
    expect((await done(alice.token, task, { done_at: '2026-12-11', done_by: bob.id })).status).toBe(400);
    expect(await logCount(task)).toBe(0);
  });

  it('MAINT-05: maintenance off is module_disabled and no log is written', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    const task = await seedTask(home, 'Off', 'FREQ=DAILY', '2026-12-11');
    await admin.query('update household set module_maintenance = false where id = $1', [home]);
    const res = await done(carol.token, task, { done_at: '2026-12-11' });
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
    expect(await logCount(task)).toBe(0);
  });
});
