import { describe, expect, it } from 'vitest';
import { PUSHABLE } from '../sync/SyncEngine.ts';

describe('MAINT-05/06: log entries sync', () => {
  it('maint_log is pushed, because the server allow-list accepts it (api/_lib/sync/tables.ts)', () => {
    expect(PUSHABLE.has('maint_log')).toBe(true);
  });
});
