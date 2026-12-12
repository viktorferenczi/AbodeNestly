import { beforeEach, describe, expect, it, vi } from 'vitest';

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
vi.mock('pg', () => ({ default: { Pool: vi.fn(() => ({ connect: vi.fn() })) } }));

import handler from '../templates/[id]/apply.ts';
import { withUser } from '../_lib/db.ts';
import { applyTemplate } from '../_lib/templates.ts';

const TPL = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const HOME = '5d1e7a90-3b2c-4f68-9a01-c7e8d9f0a1b2';
const OTHER = '9c0e1f2a-4b3d-4c5e-8f60-71829a3b4c5d';
const HOUSE = '2a6c1d3e-7b8f-4c90-8e21-5f4d3c2b1a09';
const errCode = async (res: Response) => ((await res.json()) as { error: { code: string } }).error.code;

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

const task = (title: string, rrule: string | null) => ({
  id: crypto.randomUUID(), household_id: HOME, house_id: null, asset_id: null, title, description: null, rrule,
  next_due: null, assigned_to: null, season: 'spring', created_at: 'x', updated_at: 'x', deleted_at: null, sync_seq: '7',
});

beforeEach(() => vi.mocked(withUser).mockReset());

describe('applyTemplate', () => {
  it('MAINT-12: AC1: two template items become two tasks, with the sync_seq as a number', async () => {
    const client = fakeClient(
      [{ household_id: HOME, season: 'spring' }],
      [{ enabled: true }],
      [task('Clean gutters', 'FREQ=YEARLY'), task('Service boiler', null)],
    );
    const out = await applyTemplate(client, TPL, {});
    expect(out.map((t) => t.title)).toEqual(['Clean gutters', 'Service boiler']);
    expect(out[0]).toMatchObject({ sync_seq: 7, next_due: null, season: 'spring' });
    const insert = client.queries[2];
    expect(insert?.values).toEqual([HOME, null, 'spring', TPL]);
  });

  it('MAINT-12: AC3: an unknown template is 404 and nothing is inserted', async () => {
    const client = fakeClient([]);
    await expect(applyTemplate(client, TPL, {})).rejects.toMatchObject({ status: 404, code: 'not_found' });
    expect(client.queries).toHaveLength(1);
  });

  it('MAINT-12: maintenance off is module_disabled and nothing is inserted', async () => {
    const client = fakeClient([{ household_id: HOME, season: null }], [{ enabled: false }]);
    await expect(applyTemplate(client, TPL, {})).rejects.toMatchObject({ status: 403, code: 'module_disabled' });
    expect(client.queries).toHaveLength(2);
  });

  it('MAINT-12: a global template with no house_id or household_id is 400 validation', async () => {
    const client = fakeClient([{ household_id: null, season: 'autumn' }]);
    await expect(applyTemplate(client, TPL, {})).rejects.toMatchObject({ status: 400, code: 'validation' });
    expect(client.queries).toHaveLength(1);
  });

  it('MAINT-12: a global template uses the household of the house, and the house id is stored on the tasks', async () => {
    const client = fakeClient([{ household_id: null, season: 'autumn' }], [{ household_id: HOME }], [{ enabled: true }], []);
    await applyTemplate(client, TPL, { house_id: HOUSE });
    expect(client.queries[3]?.values).toEqual([HOME, HOUSE, 'autumn', TPL]);
  });

  it('MAINT-12: a template of another household than the one named is 404', async () => {
    const client = fakeClient([{ household_id: OTHER, season: null }]);
    await expect(applyTemplate(client, TPL, { household_id: HOME })).rejects.toMatchObject({ status: 404 });
    expect(client.queries).toHaveLength(1);
  });

  it('MAINT-12: an unknown house is 404', async () => {
    const client = fakeClient([{ household_id: HOME, season: null }], []);
    await expect(applyTemplate(client, TPL, { house_id: HOUSE })).rejects.toMatchObject({ status: 404 });
  });

  it('MAINT-12: a season outside the four is stored as null', async () => {
    const client = fakeClient([{ household_id: HOME, season: 'monsoon' }], [{ enabled: true }], []);
    await applyTemplate(client, TPL, {});
    expect(client.queries[2]?.values?.[2]).toBeNull();
  });
});

describe('POST /templates/{id}/apply', () => {
  const post = (body?: string, id = TPL, auth = true) =>
    new Request(`http://x/templates/${id}/apply`, {
      method: 'POST',
      headers: { ...(auth ? { authorization: 'Bearer t' } : {}), 'content-type': 'application/json' },
      body,
    });

  it('MAINT-12: AC2: no JWT is 401 and never touches the DB', async () => {
    const res = await handler(post('{}', TPL, false));
    expect(res.status).toBe(401);
    expect(withUser).not.toHaveBeenCalled();
  });

  it.each([['not json'], ['[]'], ['{"house_id":"nope"}'], ['{"household_id":5}']])('rejects body %s with 400', async (body) => {
    const res = await handler(post(body));
    expect(res.status).toBe(400);
    expect(await errCode(res)).toBe('validation');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('MAINT-12: a non-UUID template id is 400', async () => {
    expect((await handler(post('{}', 'nope'))).status).toBe(400);
  });

  it('MAINT-12: only POST is allowed', async () => {
    expect((await handler(new Request(`http://x/templates/${TPL}/apply`, { method: 'GET', headers: { authorization: 'Bearer t' } }))).status).toBe(405);
  });

  it('MAINT-12: an empty body is accepted and the result is returned', async () => {
    vi.mocked(withUser).mockResolvedValue([] as never);
    const res = await handler(post(undefined));
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual([]);
  });
});
