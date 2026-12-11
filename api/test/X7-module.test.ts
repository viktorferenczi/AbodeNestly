import { describe, expect, it, vi } from 'vitest';
import type { Mutation } from '@abodenestly/contract';
import { pushMutations } from '../_lib/sync/push.ts';
import { SYNC_TABLES, TABLE_MODULE } from '../_lib/sync/tables.ts';

const HID = '8f6f3b9e-1c1e-4a55-9a52-0d2c5d9f7a11';
const id = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;

const upsert = (n: number, table: string, data: Record<string, unknown>): Mutation =>
  ({ id: id(n), table, op: 'upsert', row_id: id(n + 100), data, client_ts: '2026-12-10T10:00:00Z' }) as Mutation;

const flags = (shopping: boolean, pantry: boolean, maintenance: boolean) => ({
  module_shopping: shopping,
  module_pantry: pantry,
  module_maintenance: maintenance,
});

function fakeClient(row: Record<string, boolean> | undefined) {
  const calls: Array<{ text: string; values?: unknown[] }> = [];
  return {
    calls,
    query: vi.fn(async (text: string, values?: unknown[]) => {
      calls.push({ text, values });
      if (text.includes('from household')) return { rows: row ? [row] : [] };
      if (text.startsWith('select record_sync_mutation')) return { rows: [{ fresh: true }] };
      if (text.startsWith('update')) return { rows: [{ id: 'x' }] };
      return { rows: [] };
    }),
  };
}

describe('X7 module rejection', () => {
  it('X7: AC1: a pantry mutation is module_disabled when pantry is off, and nothing is written', async () => {
    const c = fakeClient(flags(true, false, true));
    const res = await pushMutations(c, HID, [upsert(1, 'pantry_item', { name: 'Milk' })]);
    expect(res.applied).toEqual([]);
    expect(res.rejected).toEqual([{ id: id(1), reason: 'module_disabled', detail: 'The pantry module is off' }]);
    expect(c.calls.some((q) => q.text.startsWith('select record_sync_mutation'))).toBe(false);
    expect(c.calls.some((q) => /^(update|insert)/.test(q.text))).toBe(false);
  });

  it('X7: AC2: a list_item in the same batch is still applied', async () => {
    const c = fakeClient(flags(true, false, true));
    const res = await pushMutations(c, HID, [
      upsert(1, 'pantry_item', { name: 'Milk' }),
      upsert(2, 'list_item', { name: 'Bread' }),
    ]);
    expect(res.applied).toEqual([id(2)]);
    expect(res.rejected.map((r) => [r.id, r.reason])).toEqual([[id(1), 'module_disabled']]);
  });

  it('X7: AC4: with every module on, a pantry mutation is not rejected for module_disabled', async () => {
    const c = fakeClient(flags(true, true, true));
    const res = await pushMutations(c, HID, [upsert(1, 'pantry_item', { name: 'Milk' })]);
    expect(res).toEqual({ applied: [id(1)], rejected: [] });
  });

  it('X7: each module rejects only its own tables, and core tables are never rejected', async () => {
    const c = fakeClient(flags(false, false, false));
    const res = await pushMutations(c, HID, [
      upsert(1, 'store', { name: 'Lidl' }),
      upsert(2, 'recipe', { name: 'Soup' }),
      upsert(3, 'house', { name: 'Home' }),
      upsert(4, 'notification', { read_at: '2026-12-10T08:00:00Z' }),
    ]);
    expect(res.applied).toEqual([id(4)]);
    expect(res.rejected.map((r) => [r.id, r.reason])).toEqual([
      [id(1), 'module_disabled'],
      [id(2), 'module_disabled'],
      [id(3), 'module_disabled'],
    ]);
  });

  it('X7: a delta on a disabled pantry is rejected before it reaches the movement insert', async () => {
    const c = fakeClient(flags(true, false, true));
    const m = { id: id(1), table: 'pantry_item', op: 'delta', row_id: id(101), data: { field: 'quantity', delta: -1, reason: 'used' }, client_ts: '2026-12-10T10:00:00Z' } as Mutation;
    const res = await pushMutations(c, HID, [m]);
    expect(res.rejected).toMatchObject([{ id: id(1), reason: 'module_disabled' }]);
    expect(c.calls.some((q) => q.text.startsWith('insert into pantry_movement'))).toBe(false);
  });

  it('X7: the flags are read once, and not at all for a core-only push or an unknown table', async () => {
    const many = fakeClient(flags(true, true, true));
    await pushMutations(many, HID, [upsert(1, 'store', { name: 'A' }), upsert(2, 'store', { name: 'B' })]);
    expect(many.calls.filter((q) => q.text.includes('from household'))).toHaveLength(1);
    const core = fakeClient(flags(false, false, false));
    await pushMutations(core, HID, [upsert(1, 'notification', { read_at: '2026-12-10T08:00:00Z' }), upsert(2, 'nope', {})]);
    expect(core.calls.some((q) => q.text.includes('from household'))).toBe(false);
  });

  it('X7: every pushable table is either mapped to a module or deliberately core', () => {
    const core = new Set(['notification']);
    const unmapped = Object.entries(SYNC_TABLES)
      .filter(([name, def]) => def.push && !TABLE_MODULE[name] && !core.has(name))
      .map(([name]) => name);
    expect(unmapped).toEqual([]);
  });
});
