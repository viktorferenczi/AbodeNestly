import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Recipe } from '@abodenestly/contract';

vi.mock('../_lib/auth.ts', async () => {
  const { ApiError } = await import('../_lib/errors.ts');
  return {
    verifyJwt: vi.fn(async (req: Request) => {
      if (!req.headers.get('authorization')) throw new ApiError(401, 'unauthorized', 'no token');
      return { sub: 'user-1', claims: { sub: 'user-1' }, token: 'tok' };
    }),
  };
});
vi.mock('../_lib/db.ts', () => ({ withUser: vi.fn() }));
const connect = vi.fn();
vi.mock('pg', () => ({ default: { Pool: vi.fn(() => ({ connect })) } }));

import canMakeHandler from '../pantry/can-make.ts';
import { withUser } from '../_lib/db.ts';
import { loadCanMake, recipesInStock, type CanMakeIngredient, type CanMakeStock } from '../_lib/canMake.ts';

const HOME = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const errCode = async (res: Response) => ((await res.json()) as { error: { code: string } }).error.code;

const recipe = (id: string, name: string): Recipe => ({
  id,
  household_id: HOME,
  name,
  instructions: null,
  created_at: '2026-12-01T00:00:00.000Z',
  updated_at: '2026-12-01T00:00:00.000Z',
  deleted_at: null,
  sync_seq: 1,
});
const need = (recipe_id: string, name_key: string, quantity: number | string | null = null, unit: string | null = null): CanMakeIngredient => ({
  recipe_id,
  name_key,
  quantity,
  unit,
});
const have = (name_key: string, quantity: number | string, unit_key = ''): CanMakeStock => ({ name_key, unit_key, quantity });

function fakeClient(...answers: Array<Array<Record<string, unknown>>>) {
  const queries: Array<{ text: string; values?: unknown[] }> = [];
  return {
    queries,
    query: vi.fn(async (text: string, values?: unknown[]) => {
      queries.push({ text, values });
      return { rows: answers.shift() ?? [] };
    }),
  };
}

beforeEach(() => {
  vi.mocked(withUser).mockReset();
});

describe('recipesInStock', () => {
  const pasta = recipe('r1', 'Pasta');
  const soup = recipe('r2', 'Soup');

  it('PANT-12: AC1: a recipe with every ingredient in stock is included', () => {
    const out = recipesInStock([pasta], [need('r1', 'spaghetti', 500, 'g'), need('r1', 'salt')], [have('spaghetti', '750', 'g'), have('salt', 1)]);
    expect(out.map((r) => r.id)).toEqual(['r1']);
  });

  it('PANT-12: AC2: one missing ingredient leaves the recipe out', () => {
    const out = recipesInStock([pasta, soup], [need('r1', 'spaghetti'), need('r1', 'sauce'), need('r2', 'leek')], [have('spaghetti', 1), have('leek', 2)]);
    expect(out.map((r) => r.id)).toEqual(['r2']);
  });

  it('PANT-12: an ingredient with a quantity needs the stock in its unit to cover it', () => {
    const ingredients = [need('r1', 'spaghetti', 500, 'g')];
    expect(recipesInStock([pasta], ingredients, [have('spaghetti', 400, 'g')])).toEqual([]);
    expect(recipesInStock([pasta], ingredients, [have('spaghetti', 300, 'g'), have('spaghetti', 200, 'g')])).toHaveLength(1);
    // The unit is compared ignoring case and spaces.
    expect(recipesInStock([pasta], [need('r1', 'spaghetti', 500, ' G ')], [have('spaghetti', 500, 'g')])).toHaveLength(1);
  });

  it('PANT-12: stock held only in another unit counts when it is positive, since amounts cannot be compared', () => {
    expect(recipesInStock([pasta], [need('r1', 'milk', 2, 'l')], [have('milk', 1, 'pack')])).toHaveLength(1);
    expect(recipesInStock([pasta], [need('r1', 'milk', 2, 'l')], [have('milk', 0, 'pack')])).toEqual([]);
  });

  it('PANT-12: an ingredient without a quantity needs anything above zero in stock', () => {
    expect(recipesInStock([pasta], [need('r1', 'salt')], [have('salt', 0)])).toEqual([]);
    expect(recipesInStock([pasta], [need('r1', 'salt')], [have('salt', '0.5', 'kg')])).toHaveLength(1);
  });

  it('PANT-12: the same ingredient listed twice in a recipe needs the amounts added up', () => {
    const twice = [need('r1', 'sugar', 100, 'g'), need('r1', 'sugar', 50, 'g')];
    expect(recipesInStock([pasta], twice, [have('sugar', 100, 'g')])).toEqual([]);
    expect(recipesInStock([pasta], twice, [have('sugar', 150, 'g')])).toHaveLength(1);
    // A listing without an amount adds nothing; a different unit is its own ingredient.
    expect(recipesInStock([pasta], [need('r1', 'sugar', 100, 'g'), need('r1', 'sugar')], [have('sugar', 100, 'g')])).toHaveLength(1);
    expect(recipesInStock([pasta], [need('r1', 'sugar', 100, 'g'), need('r1', 'sugar', 2, 'tsp')], [have('sugar', 100, 'g')])).toHaveLength(1);
  });

  it('PANT-12: amounts are compared at three decimals, so float noise does not make a recipe short', () => {
    const twice = [need('r1', 'flour', 0.7, 'kg'), need('r1', 'flour', 0.1, 'kg')];
    expect(recipesInStock([pasta], twice, [have('flour', 0.8, 'kg')])).toHaveLength(1);
    expect(recipesInStock([pasta], twice, [have('flour', 0.799, 'kg')])).toEqual([]);
  });

  it('PANT-12: a recipe with no ingredients cannot be made, and results sort by name', () => {
    const apple = recipe('r3', 'apple pie');
    const out = recipesInStock([soup, pasta, recipe('r4', 'Empty'), apple], [need('r1', 'a'), need('r2', 'a'), need('r3', 'a')], [have('a', 1)]);
    expect(out.map((r) => r.name)).toEqual(['apple pie', 'Pasta', 'Soup']);
  });
});

describe('loadCanMake', () => {
  it('PANT-12: a non-member is 403 before any data is read', async () => {
    const client = fakeClient([]);
    await expect(loadCanMake(client, HOME)).rejects.toMatchObject({ status: 403, code: 'forbidden' });
    expect(client.queries).toHaveLength(1);
  });

  it('PANT-12: pantry off is module_disabled', async () => {
    const client = fakeClient([{ enabled: false }]);
    await expect(loadCanMake(client, HOME)).rejects.toMatchObject({ status: 403, code: 'module_disabled' });
  });

  it('PANT-12: reads one household, only live rows, and combines them', async () => {
    const client = fakeClient(
      [{ enabled: true }],
      [{ ...recipe('r1', 'Pasta'), sync_seq: '1' }],
      [need('r1', 'spaghetti', '500', 'g')],
      [have('spaghetti', '750', 'g')],
    );
    const made = await loadCanMake(client, HOME);
    expect(made).toHaveLength(1);
    // bigint arrives from pg as text; the answer carries an integer.
    expect(made[0]!.sync_seq).toBe(1);
    const [, recipes, ingredients, stock] = client.queries;
    for (const q of [recipes!, ingredients!, stock!]) expect(q.values).toEqual([HOME]);
    expect(recipes!.text).toContain('deleted_at is null');
    expect(ingredients!.text).toContain('ri.deleted_at is null');
    expect(ingredients!.text).toContain('r.deleted_at is null');
    expect(stock!.text).toContain('deleted_at is null');
    expect(stock!.text).toContain('quantity > 0');
  });
});

describe('GET /pantry/can-make', () => {
  const get = (path: string, token: string | null = 'jwt') =>
    canMakeHandler(new Request(`http://x${path}`, { headers: token ? { authorization: `Bearer ${token}` } : {} }));

  it('PANT-12: AC3: no JWT is 401 and never reaches the database', async () => {
    const res = await get(`/pantry/can-make?household_id=${HOME}`, null);
    expect(res.status).toBe(401);
    expect(await errCode(res)).toBe('unauthorized');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('PANT-12: a household_id that is not a UUID, or none, is a validation error', async () => {
    const bad = await get('/pantry/can-make?household_id=nope');
    expect(bad.status).toBe(400);
    expect(await errCode(bad)).toBe('validation');
    expect((await get('/pantry/can-make')).status).toBe(400);
    expect(withUser).not.toHaveBeenCalled();
  });

  it('PANT-12: only GET is allowed', async () => {
    const res = await canMakeHandler(new Request('http://x/pantry/can-make', { method: 'POST', headers: { authorization: 'Bearer t' } }));
    expect(res.status).toBe(405);
  });

  it('PANT-12: the answer is the loaded recipes, with the lower-cased household id', async () => {
    vi.mocked(withUser).mockImplementation(async (_claims, fn) => fn(fakeClient([{ enabled: true }], [], [], []) as never));
    const res = await get(`/pantry/can-make?household_id=${HOME.toUpperCase()}`);
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual([]);
  });
});
