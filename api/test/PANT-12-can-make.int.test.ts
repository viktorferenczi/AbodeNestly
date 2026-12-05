import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { Recipe } from '@abodenestly/contract';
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
    body: JSON.stringify({ email: `pant12-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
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

// The service connection writes the fixtures directly (a pantry quantity is only written by movements for members).
async function seedItem(household: string, name: string, quantity: number, unit: string | null = null) {
  await admin.query('insert into pantry_item (household_id, name, quantity, unit) values ($1, $2, $3, $4)', [
    household,
    name,
    quantity,
    unit,
  ]);
}

async function seedRecipe(household: string, name: string, ingredients: Array<[string, number | null, string | null]>) {
  const { rows } = await admin.query('insert into recipe (household_id, name) values ($1, $2) returning id', [household, name]);
  for (const [ingredient, quantity, unit] of ingredients) {
    await admin.query('insert into recipe_ingredient (household_id, recipe_id, name, quantity, unit) values ($1, $2, $3, $4, $5)', [
      household,
      rows[0].id,
      ingredient,
      quantity,
      unit,
    ]);
  }
  return rows[0].id as string;
}

const names = async (user: User, household: string) =>
  ((await (await call('GET', `/pantry/can-make?household_id=${household}`, user.token)).json()) as Recipe[]).map((r) => r.name);

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  aliceHome = await createHousehold(alice, 'Alice home');
  bobHome = await createHousehold(bob, 'Bob home');
  await admin.query('update household set module_pantry = true where id = any($1)', [[aliceHome, bobHome]]);
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('GET /pantry/can-make (PANT-12-api)', () => {
  it('PANT-12: AC1 and AC2: a recipe with everything in stock is listed, one with a missing ingredient is not', async () => {
    await seedItem(aliceHome, 'Spaghetti', 750, 'g');
    await seedItem(aliceHome, 'Salt', 1);
    await seedRecipe(aliceHome, 'Pasta', [
      ['spaghetti', 500, 'g'],
      ['SALT', null, null],
    ]);
    await seedRecipe(aliceHome, 'Pasta with sauce', [
      ['Spaghetti', 500, 'g'],
      ['Tomato sauce', 1, 'jar'],
    ]);
    await seedRecipe(aliceHome, 'Plain rice', [['Rice', 200, 'g']]);

    const res = await call('GET', `/pantry/can-make?household_id=${aliceHome}`, alice.token);
    expect(res.status).toBe(200);
    const recipes = (await res.json()) as Recipe[];
    expect(recipes.map((r) => r.name)).toEqual(['Pasta']);
    expect(recipes[0]).toMatchObject({ household_id: aliceHome, instructions: null, deleted_at: null });
    expect(typeof recipes[0]!.sync_seq).toBe('number');
  });

  it('PANT-12: stock too small, an empty item, or a deleted item does not count; a deleted recipe is not listed', async () => {
    await seedItem(aliceHome, 'Flour', 100, 'g');
    await seedItem(aliceHome, 'Eggs', 0);
    await admin.query("insert into pantry_item (household_id, name, quantity, deleted_at) values ($1, 'Milk', 5, now())", [aliceHome]);
    await seedRecipe(aliceHome, 'Pancakes', [['Flour', 300, 'g']]);
    await seedRecipe(aliceHome, 'Omelette', [['Eggs', null, null]]);
    await seedRecipe(aliceHome, 'Milk pudding', [['Milk', null, null]]);
    const gone = await seedRecipe(aliceHome, 'Flour paste', [['Flour', 50, 'g']]);
    expect(await names(alice, aliceHome)).toContain('Flour paste');
    await admin.query('update recipe set deleted_at = now() where id = $1', [gone]);

    const listed = await names(alice, aliceHome);
    expect(listed).not.toContain('Pancakes');
    expect(listed).not.toContain('Omelette');
    expect(listed).not.toContain('Milk pudding');
    expect(listed).not.toContain('Flour paste');
  });

  it('PANT-12: AC3: no JWT is 401', async () => {
    expect((await call('GET', `/pantry/can-make?household_id=${aliceHome}`, null)).status).toBe(401);
  });

  it('PANT-12: another household is 403, an unknown one is 403, and no foreign recipe ever shows', async () => {
    await seedItem(bobHome, 'Truffle', 1);
    await seedRecipe(bobHome, 'Bobs truffle dish', [['Truffle', null, null]]);
    expect((await call('GET', `/pantry/can-make?household_id=${bobHome}`, alice.token)).status).toBe(403);
    expect((await call('GET', `/pantry/can-make?household_id=${crypto.randomUUID()}`, alice.token)).status).toBe(403);
    expect(await names(alice, aliceHome)).not.toContain('Bobs truffle dish');
    expect(await names(bob, bobHome)).toContain('Bobs truffle dish');
  });

  it('PANT-12: pantry off is module_disabled', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    await admin.query('update household set module_pantry = false where id = $1', [home]);
    const res = await call('GET', `/pantry/can-make?household_id=${home}`, carol.token);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
  });
});
