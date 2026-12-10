import { describe, expect, it, vi } from 'vitest';
import type { Mutation } from '@abodenestly/contract';
import { activitySummary, checkedOff, clip, recordActivity, recordTaskDone } from '../_lib/activity.ts';
import { acceptInvite } from '../_lib/invites.ts';
import { pushMutations } from '../_lib/sync/push.ts';

const HID = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const USER = '3b1f9a2c-5d4e-4c7b-8a90-1e2f3a4b5c6d';
const id = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;

type Call = { text: string; values?: unknown[] };

// Answers by query text, so the order of the lookups does not matter to a test.
function fakeClient(answers: Record<string, Array<Record<string, unknown>>> = {}) {
  const calls: Call[] = [];
  return {
    calls,
    activity: () => calls.filter((q) => q.text.startsWith('insert into activity')),
    query: vi.fn(async (text: string, values?: unknown[]) => {
      calls.push({ text, values });
      if (text.startsWith('select record_sync_mutation')) return { rows: [{ fresh: true }] };
      for (const [prefix, rows] of Object.entries(answers)) if (text.startsWith(prefix)) return { rows };
      if (text.startsWith('update')) return { rows: [{ id: 'x' }] };
      return { rows: [] };
    }),
  };
}

const check = (n: number, data: Record<string, unknown> = { checked: true }): Mutation =>
  ({ id: id(n), table: 'list_item', op: 'upsert', row_id: id(n + 100), data, client_ts: '2026-12-10T10:00:00Z' }) as Mutation;
const delta = (n: number, reason: string): Mutation =>
  ({ id: id(n), table: 'pantry_item', op: 'delta', row_id: id(n + 100), data: { field: 'quantity', delta: -1, reason }, client_ts: '2026-12-10T10:00:00Z' }) as Mutation;

describe('X6 summary builder', () => {
  it('X6: a check-off names the actor and the item', () => {
    expect(activitySummary('Anna', checkedOff('Milk'))).toBe('Anna checked off Milk');
  });

  it('X6: a missing or blank name reads as Someone, and long or multi-line text is clipped to one line', () => {
    expect(activitySummary(null, checkedOff('Milk'))).toBe('Someone checked off Milk');
    expect(activitySummary('  ', checkedOff('Milk'))).toBe('Someone checked off Milk');
    expect(clip('a\n b   c')).toBe('a b c');
    expect(clip('x'.repeat(200)).length).toBe(80);
    expect(clip('x'.repeat(200)).endsWith('…')).toBe(true);
  });
});

describe('X6 activity written by sync', () => {
  it('X6: AC1: checking off a list item writes one activity row naming the actor and the item', async () => {
    const c = fakeClient({
      'select checked': [{ checked: false }],
      'select name from list_item': [{ name: 'Milk' }],
      'select display_name': [{ display_name: 'Anna' }],
    });
    const res = await pushMutations(c, HID, [check(1)]);
    expect(res.applied).toEqual([id(1)]);
    expect(c.activity()).toHaveLength(1);
    expect(c.activity()[0]!.values).toEqual([HID, 'shopping', 'list_item', id(101), 'checked', 'Anna checked off Milk']);
  });

  it('X6: an item that was already checked, or an edit that does not check it, writes nothing', async () => {
    const already = fakeClient({ 'select checked': [{ checked: true }], 'select name from list_item': [{ name: 'Milk' }] });
    await pushMutations(already, HID, [check(1)]);
    expect(already.activity()).toHaveLength(0);
    const rename = fakeClient({ 'select name from list_item': [{ name: 'Milk' }] });
    await pushMutations(rename, HID, [check(1, { name: 'Oat milk' }), check(2, { checked: false })]);
    expect(rename.activity()).toHaveLength(0);
  });

  it('X6: AC2: a pantry movement used or added writes a row, and another reason does not', async () => {
    const answers = { 'select name from pantry_item': [{ name: 'Flour' }], 'select display_name': [{ display_name: 'Anna' }] };
    const c = fakeClient(answers);
    await pushMutations(c, HID, [delta(1, 'used'), delta(2, 'added'), delta(3, 'adjusted'), delta(4, 'expired')]);
    expect(c.activity().map((q) => [q.values![4], q.values![5]])).toEqual([
      ['used', 'Anna used Flour'],
      ['added', 'Anna added Flour'],
    ]);
  });

  it('X6: a new pantry item writes an added row, an edit of an existing one does not', async () => {
    const created = fakeClient({ 'update pantry_item': [], 'insert into pantry_item': [{ id: 'x' }], 'select name from pantry_item': [{ name: 'Rice' }] });
    const m = { id: id(1), table: 'pantry_item', op: 'upsert', row_id: id(101), data: { name: 'Rice' }, client_ts: '2026-12-10T10:00:00Z' } as Mutation;
    await pushMutations(created, HID, [m]);
    expect(created.activity().map((q) => q.values![5])).toEqual(['Someone added Rice']);
    const edited = fakeClient({ 'select name from pantry_item': [{ name: 'Rice' }] });
    await pushMutations(edited, HID, [m]);
    expect(edited.activity()).toHaveLength(0);
  });

  it('X6: a rejected mutation writes no activity', async () => {
    const c = fakeClient({ 'select checked': [{ checked: false }], 'select name from list_item': [{ name: 'Milk' }] });
    c.query.mockImplementationOnce(async () => ({ rows: [] })); // advisory lock
    const bad = check(1, { checked: true, bogus: 1 });
    const res = await pushMutations(c, HID, [bad]);
    expect(res.rejected).toMatchObject([{ id: id(1), reason: 'validation' }]);
    expect(c.activity()).toHaveLength(0);
  });
});

describe('X6 task done and member joined', () => {
  it('X6: AC3: finishing a task writes a done row with the task title', async () => {
    const c = fakeClient({ 'select title': [{ title: 'Clean gutters' }], 'select display_name': [{ display_name: 'Anna' }] });
    await recordTaskDone(c, HID, id(7));
    expect(c.activity()[0]!.values).toEqual([HID, 'maintenance', 'maint_task', id(7), 'done', 'Anna finished Clean gutters']);
  });

  it('X6: a task the caller cannot see writes nothing', async () => {
    const c = fakeClient();
    await recordTaskDone(c, HID, id(7));
    expect(c.activity()).toHaveLength(0);
  });

  it('X6: AC4: accepting an invite writes a joined row when the caller was added', async () => {
    const c = fakeClient({
      'select accept_invite': [{ household_id: HID }],
      'select (updated_at': [{ fresh: true }],
      'select auth.uid()': [{ id: USER }],
      'select display_name': [{ display_name: 'Ben' }],
    });
    expect(await acceptInvite(c, 'abcdef012345')).toEqual({ household_id: HID });
    expect(c.activity()[0]!.values).toEqual([HID, 'core', 'member', USER, 'joined', 'Ben joined the household']);
  });

  it('X6: accepting an invite as someone who is already a member writes nothing', async () => {
    const c = fakeClient({ 'select accept_invite': [{ household_id: HID }], 'select (updated_at': [{ fresh: false }] });
    await acceptInvite(c, 'abcdef012345');
    expect(c.activity()).toHaveLength(0);
  });

  it('X6: recordActivity inserts as the caller (actor_id is auth.uid())', async () => {
    const c = fakeClient();
    await recordActivity(c, HID, { module: 'core', entity: 'member', entityId: USER, action: 'joined', what: 'joined the household' });
    expect(c.activity()[0]!.text).toContain('auth.uid()');
  });
});
