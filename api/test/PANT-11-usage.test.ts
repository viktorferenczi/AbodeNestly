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
const connect = vi.fn();
vi.mock('pg', () => ({ default: { Pool: vi.fn(() => ({ connect })) } }));

import usageHandler from '../pantry/usage.ts';
import { withUser } from '../_lib/db.ts';
import { loadUsage, toUsageStats } from '../_lib/usage.ts';

const HOME = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const NOW = new Date('2026-12-14T12:00:00.000Z');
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

describe('toUsageStats', () => {
  it('PANT-11: AC1: five used over a two-week history is 2.5 a week', () => {
    // Movements on 30 Nov (-2) and 8 Dec (-3); the first in the window is exactly 14 days before now.
    const out = toUsageStats(
      [
        {
          name_key: 'milk',
          name: 'Milk',
          unit: 'l',
          consumed: '5',
          first_at: '2026-11-30T12:00:00.000Z',
          last_restocked: '2026-11-30T12:00:00.000Z',
        },
      ],
      NOW,
    );
    expect(out).toEqual([{ name_key: 'milk', name: 'Milk', unit: 'l', per_week: 2.5, last_restocked: '2026-11-30' }]);
  });

  it('PANT-11: history older than 8 weeks is averaged over 8 weeks, not over the days since the last use', () => {
    const [stat] = toUsageStats(
      [{ name_key: 'oil', name: 'Oil', unit: null, consumed: 8, first_at: '2026-09-01T12:00:00.000Z', last_restocked: null }],
      NOW,
    );
    expect(stat!.per_week).toBe(1);
  });

  it('PANT-11: never divides by less than one week', () => {
    const [stat] = toUsageStats(
      [{ name_key: 'eggs', name: 'Eggs', unit: null, consumed: 6, first_at: '2026-12-13T12:00:00.000Z', last_restocked: null }],
      NOW,
    );
    expect(stat!.per_week).toBe(6);
    expect(stat!.last_restocked).toBeNull();
  });

  it('PANT-11: an item nothing was used from is 0 a week, and the busiest item comes first', () => {
    const out = toUsageStats(
      [
        { name_key: 'salt', name: 'Salt', unit: null, consumed: null, first_at: null, last_restocked: null },
        { name_key: 'rice', name: 'Rice', unit: 'kg', consumed: 4, first_at: new Date('2026-11-30T12:00:00.000Z'), last_restocked: null },
      ],
      NOW,
    );
    expect(out.map((s) => [s.name_key, s.per_week])).toEqual([
      ['rice', 2],
      ['salt', 0],
    ]);
  });
});

describe('loadUsage', () => {
  it('PANT-11: AC3: a non-member is 403 before any data is read', async () => {
    // RLS hides the household row from a non-member.
    const client = fakeClient([]);
    await expect(loadUsage(client, HOME, NOW)).rejects.toMatchObject({ status: 403, code: 'forbidden' });
    expect(client.queries).toHaveLength(1);
  });

  it('PANT-11: pantry off is module_disabled', async () => {
    const client = fakeClient([{ enabled: false }]);
    await expect(loadUsage(client, HOME, NOW)).rejects.toMatchObject({ status: 403, code: 'module_disabled' });
  });

  it('PANT-11: reads one household, only live items, from the start of the 8-week window', async () => {
    const client = fakeClient([{ enabled: true }], []);
    await expect(loadUsage(client, HOME, NOW)).resolves.toEqual([]);
    const { text, values } = client.queries[1]!;
    expect(values).toEqual([HOME, '2026-10-19T12:00:00.000Z']);
    expect(text).toContain('i.household_id = $1');
    expect(text).toContain('i.deleted_at is null');
    expect(text).toContain("m.reason = 'used'");
  });
});

describe('GET /pantry/usage', () => {
  const get = (path: string, token: string | null = 'jwt') =>
    usageHandler(new Request(`http://x${path}`, { headers: token ? { authorization: `Bearer ${token}` } : {} }));

  it('PANT-11: AC2: no JWT is 401 and never reaches the database', async () => {
    const res = await get(`/pantry/usage?household_id=${HOME}`, null);
    expect(res.status).toBe(401);
    expect(await errCode(res)).toBe('unauthorized');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('PANT-11: a household_id that is not a UUID is a validation error', async () => {
    const res = await get('/pantry/usage?household_id=nope');
    expect(res.status).toBe(400);
    expect(await errCode(res)).toBe('validation');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('PANT-11: a missing household_id is a validation error', async () => {
    expect((await get('/pantry/usage')).status).toBe(400);
  });

  it('PANT-11: only GET is allowed', async () => {
    const res = await usageHandler(new Request('http://x/pantry/usage', { method: 'POST', headers: { authorization: 'Bearer t' } }));
    expect(res.status).toBe(405);
  });

  it('PANT-11: answers the stats as a JSON array', async () => {
    vi.mocked(withUser).mockResolvedValue([{ name_key: 'milk', name: 'Milk', unit: null, per_week: 1, last_restocked: null }]);
    const res = await get(`/pantry/usage?household_id=${HOME.toUpperCase()}`);
    expect(res.status).toBe(200);
    expect(await res.json()).toHaveLength(1);
  });
});
