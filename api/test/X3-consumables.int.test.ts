import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { ListItem } from '@abodenestly/contract';
import { createDevServer } from '../scripts/dev-server.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let bob: User;
let aliceHome: string;
let bobHome: string;
let aliceList: string;
let bobList: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `x3-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

// The service connection writes fixtures directly: the maintenance tables are not in the sync allow-list yet.
async function seedTask(household: string, title: string, consumables: Array<[string, number | null, string | null]>) {
  const { rows } = await admin.query('insert into maint_task (household_id, title) values ($1, $2) returning id', [
    household,
    title,
  ]);
  const id = rows[0].id as string;
  for (const [name, quantity, unit] of consumables) {
    await admin.query('insert into task_consumable (household_id, task_id, name, quantity, unit) values ($1, $2, $3, $4, $5)', [
      household,
      id,
      name,
      quantity,
      unit,
    ]);
  }
  return id;
}

const send = (token: string | null, task: string, list: string) =>
  call('POST', `/tasks/${task}/consumables-to-list`, token, { list_id: list });

const listOf = async (household: string) =>
  (await admin.query("select id from shopping_list where household_id = $1 and name = 'Groceries'", [household])).rows[0].id as string;

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  aliceHome = await createHousehold(alice, 'Alice home');
  bobHome = await createHousehold(bob, 'Bob home');
  await admin.query('update household set module_shopping = true, module_maintenance = true where id = any($1)', [[aliceHome, bobHome]]);
  aliceList = await listOf(aliceHome);
  bobList = await listOf(bobHome);
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('POST /tasks/{id}/consumables-to-list (X3-api)', () => {
  it('X3: AC1: two consumables become two maintenance lines tagged with the task', async () => {
    const task = await seedTask(aliceHome, 'Repaint fence', [
      ['Wood stain', 2, 'l'],
      ['Brushes', null, null],
    ]);
    const res = await send(alice.token, task, aliceList);
    expect(res.status).toBe(200);
    const items = (await res.json()) as ListItem[];
    expect(items.map((i) => i.name).sort()).toEqual(['Brushes', 'Wood stain']);
    for (const i of items) {
      expect(i.source).toBe('maintenance');
      expect(i.maint_task_id).toBe(task);
      expect(i.list_id).toBe(aliceList);
      expect(i.household_id).toBe(aliceHome);
      expect(i.created_by).toBe(alice.id);
      expect(i.checked).toBe(false);
    }
    const stain = items.find((i) => i.name === 'Wood stain');
    expect(stain).toMatchObject({ quantity: 2, unit: 'l' });
    expect(items.find((i) => i.name === 'Brushes')?.quantity).toBeNull();
    const stored = await admin.query('select count(*)::int as n from list_item where maint_task_id = $1', [task]);
    expect(stored.rows[0].n).toBe(2);
  });

  it('X3: AC2: a second call skips what is still unchecked on the list, and re-adds what was checked off', async () => {
    const task = await seedTask(aliceHome, 'Service boiler', [['Filter', 1, null]]);
    expect(((await (await send(alice.token, task, aliceList)).json()) as ListItem[]).length).toBe(1);
    expect(((await (await send(alice.token, task, aliceList)).json()) as ListItem[]).length).toBe(0);
    await admin.query('update list_item set checked = true where maint_task_id = $1', [task]);
    expect(((await (await send(alice.token, task, aliceList)).json()) as ListItem[]).length).toBe(1);
    const open = await admin.query('select count(*)::int as n from list_item where maint_task_id = $1 and not checked', [task]);
    expect(open.rows[0].n).toBe(1);
  });

  it('X3: two concurrent calls for the same task and list add each consumable once', async () => {
    const task = await seedTask(aliceHome, 'Race', [
      ['Sandpaper', 3, null],
      ['Gloves', 1, null],
    ]);
    const results = await Promise.all(Array.from({ length: 4 }, () => send(alice.token, task, aliceList)));
    expect(results.map((r) => r.status)).toEqual([200, 200, 200, 200]);
    const stored = await admin.query('select count(*)::int as n from list_item where maint_task_id = $1 and not checked', [task]);
    expect(stored.rows[0].n).toBe(2);
  });

  it('X3: AC3: shopping off is module_disabled and no line is inserted', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    const list = await listOf(home);
    const task = await seedTask(home, 'Paint', [['Primer', 1, 'l']]);
    await admin.query('update household set module_shopping = false where id = $1', [home]);
    const res = await send(carol.token, task, list);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
    const stored = await admin.query('select count(*)::int as n from list_item where maint_task_id = $1', [task]);
    expect(stored.rows[0].n).toBe(0);
  });

  it('X3: AC4: no JWT is 401', async () => {
    const task = await seedTask(aliceHome, 'Anything', [['Thing', 1, null]]);
    expect((await send(null, task, aliceList)).status).toBe(401);
  });

  it('X3: another household cannot use the task, and a list of another household is not accepted', async () => {
    const task = await seedTask(aliceHome, 'Private job', [['Secret paint', 1, 'l']]);
    expect((await send(bob.token, task, bobList)).status).toBe(404);
    expect((await send(alice.token, task, bobList)).status).toBe(404);
    expect((await send(alice.token, crypto.randomUUID(), aliceList)).status).toBe(404);
    const stored = await admin.query('select count(*)::int as n from list_item where maint_task_id = $1', [task]);
    expect(stored.rows[0].n).toBe(0);
  });
});
