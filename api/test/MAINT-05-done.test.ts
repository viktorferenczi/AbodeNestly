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

import handler from '../tasks/[id]/done.ts';
import { withUser } from '../_lib/db.ts';
import { completeTask } from '../_lib/done.ts';
import { nextDue } from '../_lib/recurrence.ts';

const TASK = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const HOME = '5d1e7a90-3b2c-4f68-9a01-c7e8d9f0a1b2';
const errCode = async (res: Response) => ((await res.json()) as { error: { code: string } }).error.code;

describe('nextDue', () => {
  it('MAINT-05: AC1: a monthly rule moves a month on from the due date', () => {
    expect(nextDue('FREQ=MONTHLY', '2026-12-15', '2026-12-15')).toBe('2027-01-15');
  });
  it('MAINT-05: a quarterly rule keeps its rhythm when the job is done early', () => {
    expect(nextDue('FREQ=MONTHLY;INTERVAL=3', '2026-12-15', '2026-12-01')).toBe('2027-03-15');
  });
  it('MAINT-05: a job done late jumps to the next date still ahead, not one in the past', () => {
    expect(nextDue('FREQ=MONTHLY', '2026-09-15', '2026-12-20')).toBe('2027-01-15');
  });
  it('MAINT-05: a task without a due date counts from the done date', () => {
    expect(nextDue('FREQ=WEEKLY', null, '2026-12-11')).toBe('2026-12-18');
  });
  it('MAINT-05: a finished series gives null', () => {
    expect(nextDue('FREQ=DAILY;COUNT=1', '2026-12-11', '2026-12-11')).toBeNull();
  });
  it('MAINT-05: an hourly rule still moves at least a day', () => {
    expect(nextDue('FREQ=HOURLY', '2026-12-11', '2026-12-11')).toBe('2026-12-12');
  });
  it('MAINT-05: an unreadable rule is a validation error', () => {
    expect(() => nextDue('garbage', null, '2026-12-11')).toThrowError(/invalid recurrence/);
  });
});

const taskRow = (over: Record<string, unknown> = {}) => ({
  id: TASK, household_id: HOME, house_id: null, asset_id: null, title: 'Service boiler', description: null,
  rrule: 'FREQ=MONTHLY', next_due: new Date(2026, 11, 15), assigned_to: null, season: null,
  created_at: 'x', updated_at: 'x', deleted_at: null, sync_seq: '3', enabled: true, ...over,
});
const logRow = { id: 'l1', household_id: HOME, task_id: TASK, asset_id: null, done_at: new Date(2026, 11, 15), done_by: 'user-1',
  contractor_id: null, cost: '12.50', notes: null, created_at: 'x', updated_at: 'x', deleted_at: null, sync_seq: '9' };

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

describe('completeTask', () => {
  it('MAINT-05: AC1: a recurring task gets a log and a rolled next_due', async () => {
    const client = fakeClient([taskRow()], [{ '?column?': 1 }], [logRow], [taskRow({ next_due: new Date(2027, 0, 15) })], [{ display_name: 'A' }], [{ title: 'Service boiler' }], []);
    const out = await completeTask(client, 'user-1', TASK, { done_at: '2026-12-15', cost: 12.5 });
    expect(out.log).toMatchObject({ done_at: '2026-12-15', cost: 12.5, sync_seq: 9 });
    expect(out.task.next_due).toBe('2027-01-15');
    const update = client.queries.find((q) => q.text.startsWith('update maint_task'));
    expect(update?.values).toEqual(['2027-01-15', TASK]);
  });

  it('MAINT-05: AC2: a one-off task gets a log and next_due is not touched', async () => {
    const client = fakeClient([taskRow({ rrule: null, next_due: new Date(2026, 11, 20) })], [{ '?column?': 1 }], [logRow], [], [], []);
    const out = await completeTask(client, 'user-1', TASK, { done_at: '2026-12-15' });
    expect(out.task.next_due).toBe('2026-12-20');
    expect(client.queries.some((q) => q.text.startsWith('update maint_task'))).toBe(false);
  });

  it('MAINT-05: an unknown task is 404 and no log is written', async () => {
    const client = fakeClient([]);
    await expect(completeTask(client, 'user-1', TASK, { done_at: '2026-12-15' })).rejects.toMatchObject({ status: 404 });
    expect(client.queries).toHaveLength(1);
  });

  it('MAINT-05: maintenance off is module_disabled and no log is written', async () => {
    const client = fakeClient([taskRow({ enabled: false })]);
    await expect(completeTask(client, 'user-1', TASK, { done_at: '2026-12-15' })).rejects.toMatchObject({ status: 403, code: 'module_disabled' });
    expect(client.queries).toHaveLength(1);
  });

  it('MAINT-05: a done_by who is not a member is 400 and no log is written', async () => {
    const client = fakeClient([taskRow()], []);
    await expect(completeTask(client, 'user-1', TASK, { done_at: '2026-12-15', done_by: HOME })).rejects.toMatchObject({ status: 400 });
    expect(client.queries.some((q) => q.text.includes('insert into maint_log'))).toBe(false);
  });

  it('MAINT-05: an unreadable stored rule is 400 and no log is written', async () => {
    const client = fakeClient([taskRow({ rrule: 'garbage' })], [{ '?column?': 1 }]);
    await expect(completeTask(client, 'user-1', TASK, { done_at: '2026-12-15' })).rejects.toMatchObject({ status: 400 });
    expect(client.queries.some((q) => q.text.includes('insert into maint_log'))).toBe(false);
  });
});

describe('POST /tasks/{id}/done', () => {
  const post = (body: string, auth = true, id = TASK) =>
    new Request(`http://x/tasks/${id}/done`, {
      method: 'POST',
      headers: { ...(auth ? { authorization: 'Bearer t' } : {}), 'content-type': 'application/json' },
      body,
    });
  beforeEach(() => vi.mocked(withUser).mockReset());

  it('MAINT-05: AC3: no JWT is 401 and never touches the DB', async () => {
    expect((await handler(post('{"done_at":"2026-12-15"}', false))).status).toBe(401);
    expect(withUser).not.toHaveBeenCalled();
  });

  it.each([['{}'], ['{"done_at":"not a date"}'], ['{"done_at":"2026-02-30"}'], ['{"done_at":"2026-12-15T10:00:00Z"}'],
    ['{"done_at":"2026-12-15","cost":-1}'], ['{"done_at":"2026-12-15","cost":"5"}'], ['{"done_at":"2026-12-15","done_by":"x"}'], ['[]'], ['nope']])(
    'MAINT-05: AC4: body %s is 400 validation and never touches the DB',
    async (body) => {
      const res = await handler(post(body));
      expect(res.status).toBe(400);
      expect(await errCode(res)).toBe('validation');
      expect(withUser).not.toHaveBeenCalled();
    },
  );

  it('MAINT-05: a non-UUID task id is 400', async () => {
    expect((await handler(post('{"done_at":"2026-12-15"}', true, 'nope'))).status).toBe(400);
  });

  it('MAINT-05: a valid call returns what completeTask returned', async () => {
    vi.mocked(withUser).mockResolvedValue({ log: {}, task: {} } as never);
    const res = await handler(post('{"done_at":"2026-12-15","cost":null,"notes":"ok"}'));
    expect(res.status).toBe(200);
  });
});
