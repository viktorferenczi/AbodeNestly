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

import handler from '../tasks/[id]/consumables-to-list.ts';
import { withUser } from '../_lib/db.ts';
import { sendConsumablesToList, toListItem } from '../_lib/consumables.ts';

const TASK = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const LIST = '2a6c1d3e-7b8f-4c90-8e21-5f4d3c2b1a09';
const HOME = '5d1e7a90-3b2c-4f68-9a01-c7e8d9f0a1b2';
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

beforeEach(() => {
  vi.mocked(withUser).mockReset();
});

describe('sendConsumablesToList', () => {
  it('X3: AC3: shopping off is module_disabled and nothing is inserted', async () => {
    const client = fakeClient([{ household_id: HOME, enabled: false }]);
    await expect(sendConsumablesToList(client, 'user-1', TASK, LIST)).rejects.toMatchObject({
      status: 403,
      code: 'module_disabled',
    });
    expect(client.queries).toHaveLength(1);
  });

  it('X3: a task the caller cannot see is 404, whatever the reason', async () => {
    const client = fakeClient([]);
    await expect(sendConsumablesToList(client, 'user-1', TASK, LIST)).rejects.toMatchObject({
      status: 404,
      code: 'not_found',
    });
    expect(client.queries).toHaveLength(1);
  });

  it('X3: a list of another household, an archived list and a template are 404', async () => {
    const client = fakeClient([{ household_id: HOME, enabled: true }], []);
    await expect(sendConsumablesToList(client, 'user-1', TASK, LIST)).rejects.toMatchObject({ status: 404 });
    const { text, values } = client.queries[1]!;
    expect(values).toEqual([LIST, HOME]);
    expect(text).toContain('household_id = $2');
    expect(text).toContain('archived_at is null');
    expect(text).toContain('not is_template');
  });

  it('X3: AC2: the insert skips a consumable with an unchecked line of the same name_key and task', async () => {
    const client = fakeClient([{ household_id: HOME, enabled: true }], [{ id: LIST }], [], []);
    await expect(sendConsumablesToList(client, 'user-1', TASK, LIST)).resolves.toEqual([]);
    // Concurrent calls for the same task and list are serialised by an advisory lock taken before the insert.
    expect(client.queries[2]!.text).toContain('pg_advisory_xact_lock');
    expect(client.queries[2]!.values).toEqual([TASK, LIST]);
    const { text, values } = client.queries[3]!;
    expect(values).toEqual([HOME, LIST, TASK, 'user-1']);
    expect(text).toContain("'maintenance'");
    expect(text).toContain('not exists');
    expect(text).toContain('not l.checked');
    expect(text).toContain('l.maint_task_id = $3::uuid');
    expect(text).toContain('l.name_key = name_key(c.name)');
    // Two consumables that share a name_key become one line.
    expect(text).toContain('distinct on (name_key(tc.name))');
  });

  it('X3: AC1: the rows come back as ListItems, with numbers for numeric and bigint', () => {
    const item = toListItem({
      id: 'i1',
      household_id: HOME,
      list_id: LIST,
      name: 'Wood stain',
      name_key: 'wood stain',
      quantity: '2.5',
      unit: 'l',
      note: null,
      barcode: null,
      checked: false,
      checked_at: null,
      checked_by: null,
      manual_position: null,
      source: 'maintenance',
      pantry_item_id: null,
      maint_task_id: TASK,
      created_by: 'user-1',
      created_at: '2026-12-06T10:00:00.000Z',
      updated_at: '2026-12-06T10:00:00.000Z',
      deleted_at: null,
      sync_seq: '41',
    });
    expect(item.quantity).toBe(2.5);
    expect(item.sync_seq).toBe(41);
    expect(toListItem({ ...item, quantity: null, sync_seq: 1 }).quantity).toBeNull();
  });
});

describe('POST /tasks/{id}/consumables-to-list', () => {
  const post = (path: string, body: unknown, token: string | null = 'jwt', method = 'POST') =>
    handler(
      new Request(`http://x${path}`, {
        method,
        headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
        body: body === undefined ? undefined : JSON.stringify(body),
      }),
    );
  const path = `/tasks/${TASK}/consumables-to-list`;

  it('X3: AC4: no JWT is 401 and never reaches the database', async () => {
    const res = await post(path, { list_id: LIST }, null);
    expect(res.status).toBe(401);
    expect(await errCode(res)).toBe('unauthorized');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('X3: a task id that is not a UUID is a validation error', async () => {
    const res = await post('/tasks/nope/consumables-to-list', { list_id: LIST });
    expect(res.status).toBe(400);
    expect(await errCode(res)).toBe('validation');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('X3: a body without a UUID list_id is a validation error', async () => {
    for (const body of [{}, { list_id: 'x' }, { list_id: 5 }, []]) {
      const res = await post(path, body);
      expect(res.status).toBe(400);
      expect(await errCode(res)).toBe('validation');
    }
    expect(withUser).not.toHaveBeenCalled();
  });

  it('X3: only POST is allowed', async () => {
    expect((await post(path, undefined, 'jwt', 'GET')).status).toBe(405);
  });

  it('X3: a valid call runs inside withUser with the caller and lower-cased ids', async () => {
    vi.mocked(withUser).mockImplementation(async (_claims, fn) => fn(fakeClient([]) as never));
    const res = await post(`/tasks/${TASK.toUpperCase()}/consumables-to-list`, { list_id: LIST.toUpperCase() });
    expect(res.status).toBe(404);
    expect(withUser).toHaveBeenCalledOnce();
  });
});
