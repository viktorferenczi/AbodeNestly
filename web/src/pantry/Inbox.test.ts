import type { Notification } from '@abodenestly/contract';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import type { Modules } from '../core/household/HouseholdProvider.tsx';
import { inboxRows, markAllRead, markRead, noticeTarget, timeLabel, unreadCount } from './Inbox.ts';

const notice = (id: string, over: Partial<Notification> = {}): Notification => ({
  id,
  household_id: 'h1',
  user_id: 'u1',
  type: 'eat_soon',
  title: 'Eat soon',
  body: 'Milk expires 12 Dec',
  data: { pantry_item_id: 'p1' },
  created_at: '2026-12-09T07:00:00.000Z',
  sent_at: '2026-12-09T07:10:00.000Z',
  read_at: null,
  updated_at: '2026-12-09T07:00:00.000Z',
  sync_seq: 1,
  ...over,
});
const deps = { uuid: (() => { let n = 0; return () => `m${++n}`; })(), now: () => '2026-12-09T08:00:00.000Z' };
const on: Modules = { shopping: true, pantry: true, maintenance: true };

beforeEach(async () => {
  const { default: Dexie } = await import('dexie');
  await Dexie.delete('abodenestly-h1');
});

describe('PANT-16 inbox', () => {
  it('AC3: Mark all read sets read_at on every unread row and queues one read_at upsert each', async () => {
    const db = await openHouseholdDb('h1');
    await db.notification.bulkPut([notice('n1'), notice('n2'), notice('n3', { read_at: '2026-12-09T07:30:00.000Z' })]);
    expect(await markAllRead(db, 'h1', deps)).toBe(2);
    expect((await db.notification.get('n1'))?.read_at).toBe('2026-12-09T08:00:00.000Z');
    expect((await db.notification.get('n3'))?.read_at).toBe('2026-12-09T07:30:00.000Z');
    const queued = await db.outbox.toArray();
    expect(queued).toHaveLength(2);
    expect(queued.map((q) => q.payload)).toMatchObject([
      { table: 'notification', op: 'upsert', row_id: 'n1', data: { read_at: '2026-12-09T08:00:00.000Z' } },
      { table: 'notification', op: 'upsert', row_id: 'n2', data: { read_at: '2026-12-09T08:00:00.000Z' } },
    ]);
    expect(await markAllRead(db, 'h1', deps)).toBe(0);
    expect(await db.outbox.count()).toBe(2);
    await db.close();
  });

  it('AC3: markRead skips a read row and an unknown id; another household is not touched by Mark all read', async () => {
    const db = await openHouseholdDb('h1');
    await db.notification.bulkPut([notice('n1', { read_at: 'x' }), notice('other', { household_id: 'h2' })]);
    expect(await markRead(db, ['n1', 'nope'], deps)).toBe(0);
    expect(await markAllRead(db, 'h1', deps)).toBe(0);
    expect((await db.notification.get('other'))?.read_at).toBeNull();
    await db.close();
  });

  it('AC5: with no network the cached notices are still read from the local database', async () => {
    const db = await openHouseholdDb('h1');
    await db.notification.bulkPut([notice('n1'), notice('n2', { created_at: '2026-12-09T09:00:00.000Z' })]);
    const online = Object.getOwnPropertyDescriptor(Navigator.prototype, 'onLine');
    Object.defineProperty(navigator, 'onLine', { value: false, configurable: true });
    try {
      const rows = inboxRows(await db.notification.where('household_id').equals('h1').toArray());
      expect(rows.map((r) => r.id)).toEqual(['n2', 'n1']);
      expect(unreadCount(rows)).toBe(2);
    } finally {
      if (online) Object.defineProperty(Navigator.prototype, 'onLine', online);
      delete (navigator as unknown as Record<string, unknown>).onLine;
    }
    await db.close();
  });

  it('orders newest first with the id as the tie break', () => {
    const rows = inboxRows([notice('b'), notice('a'), notice('c', { created_at: '2026-12-10T00:00:00.000Z' })]);
    expect(rows.map((r) => r.id)).toEqual(['c', 'a', 'b']);
  });

  it('AC2: an eat-soon notice targets its pantry item, but not with pantry off, no item id or another type', () => {
    expect(noticeTarget(notice('n'), on)).toBe('/pantry?item=p1');
    expect(noticeTarget(notice('n'), { ...on, pantry: false })).toBeNull();
    expect(noticeTarget(notice('n', { data: {} }), on)).toBeNull();
    expect(noticeTarget(notice('n', { type: 'task_due' }), on)).toBeNull();
  });

  it('MAINT-08 AC1: a task-due notice targets its task, but not with maintenance off or no task id', () => {
    const due = (data: Notification['data']) => notice('n', { type: 'task_due', data });
    expect(noticeTarget(due({ task_id: 't1' }), on)).toBe('/maintenance/tasks/t1');
    expect(noticeTarget(due({ task_id: 't1' }), { ...on, maintenance: false })).toBeNull();
    expect(noticeTarget(due({}), on)).toBeNull();
    expect(noticeTarget(due({ pantry_item_id: 'p1' }), on)).toBeNull();
  });

  it('MAINT-11 AC1: a warranty notice targets its asset, but not with maintenance off or no asset id', () => {
    const warranty = (data: Notification['data']) => notice('n', { type: 'warranty', data });
    expect(noticeTarget(warranty({ asset_id: 'a1' }), on)).toBe('/maintenance/assets/a1');
    expect(noticeTarget(warranty({ asset_id: 'a1' }), { ...on, maintenance: false })).toBeNull();
    expect(noticeTarget(warranty({}), on)).toBeNull();
    expect(noticeTarget(warranty({ task_id: 't1' }), on)).toBeNull();
  });

  it('MAINT-08 AC2/AC3: the inbox shows only the rows the pull delivered, so a member with no task_due row (not assigned, or the preference off) sees none', () => {
    const rows = inboxRows([notice('a', { type: 'task_due', data: { task_id: 't1' } })]);
    expect(rows.map((r) => r.id)).toEqual(['a']);
    expect(inboxRows([]).filter((r) => r.type === 'task_due')).toEqual([]);
  });

  it.each([
    [30_000, 'Just now'],
    [5 * 60_000, '5 min ago'],
    [3 * 3_600_000, '3 h ago'],
    [30 * 3_600_000, 'Yesterday'],
  ])('timeLabel %i ms ago is %s', (elapsed, label) => {
    const now = new Date('2026-12-09T12:00:00.000Z');
    expect(timeLabel(new Date(now.getTime() - elapsed).toISOString(), now)).toBe(label);
  });
});
