import type { Mutation, PantryMovement } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import type { MemberRow } from '../core/api/apiClient.ts';
import { deltaLabel, historyRows, type QueuedChange } from './History.ts';

const mv = (id: string, created_at: string, sync_seq: number, over: Partial<PantryMovement> = {}) =>
  ({ id, household_id: 'h1', pantry_item_id: 'i1', delta: -1, reason: 'used', actor_id: 'u1', created_at, sync_seq, deleted_at: null, ...over }) as PantryMovement;
const queuedDelta = (id: string, row_id = 'i1', client_ts = '2026-11-29T10:00:00.000Z'): QueuedChange => ({
  table: 'pantry_item',
  op: 'delta',
  payload: { id, table: 'pantry_item', op: 'delta', row_id, data: { field: 'quantity', delta: -1, reason: 'used' }, client_ts } as Mutation,
});
const anna = { member: { user_id: 'u2', household_id: 'h1', role: 'member' }, profile: { display_name: 'Anna', avatar_path: null } } as MemberRow;

describe('PANT-07: historyRows', () => {
  it('AC4 lists the newest first and breaks a tie by sync_seq', () => {
    const rows = historyRows(
      [mv('a', '2026-11-01T10:00:00Z', 1), mv('c', '2026-11-03T10:00:00Z', 2), mv('b', '2026-11-03T10:00:00Z', 5)],
      [],
      'i1',
      null,
      'u1',
    );
    expect(rows.map((r) => r.id)).toEqual(['b', 'c', 'a']);
  });

  it('AC3 includes a queued delta for this item as pending, from the outbox or outbox_failed, and not other items', () => {
    const rows = historyRows([mv('a', '2026-11-01T10:00:00Z', 1)], [queuedDelta('q1'), queuedDelta('q2', 'other')], 'i1', null, 'u1');
    expect(rows.map((r) => [r.id, r.pending, r.who])).toEqual([
      ['q1', true, 'You'],
      ['a', false, 'You'],
    ]);
  });

  it('a pulled movement with the same id replaces the pending one', () => {
    const rows = historyRows([mv('q1', '2026-11-29T10:00:01Z', 9)], [queuedDelta('q1')], 'i1', null, 'u1');
    expect(rows).toHaveLength(1);
    expect(rows[0]?.pending).toBe(false);
  });

  it('names me "You", a cached member by name, and an unknown or null actor "Member"', () => {
    const rows = historyRows(
      [mv('a', '2026-11-01T10:00:00Z', 1, { actor_id: 'u1' }), mv('b', '2026-11-02T10:00:00Z', 2, { actor_id: 'u2' }), mv('c', '2026-11-03T10:00:00Z', 3, { actor_id: 'u9' }), mv('d', '2026-11-04T10:00:00Z', 4, { actor_id: null })],
      [],
      'i1',
      [anna],
      'u1',
    );
    expect(rows.map((r) => r.who)).toEqual(['Member', 'Member', 'Anna', 'You']);
  });

  it('leaves out soft-deleted movements and other items', () => {
    const rows = historyRows([mv('a', '2026-11-01T10:00:00Z', 1, { deleted_at: '2026-11-02T00:00:00Z' }), mv('b', '2026-11-01T10:00:00Z', 2, { pantry_item_id: 'x' })], [], 'i1', null, 'u1');
    expect(rows).toEqual([]);
  });

  it('formats the delta with a real minus sign and the unit', () => {
    expect(deltaLabel(2, 'pcs')).toBe('+2 pcs');
    expect(deltaLabel(-0.5, 'kg')).toBe('−0.5 kg');
    expect(deltaLabel(-1, null)).toBe('−1');
  });
});
