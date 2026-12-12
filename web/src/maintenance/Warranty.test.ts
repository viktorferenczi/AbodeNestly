import { describe, expect, it } from 'vitest';
import { warrantyState } from './Assets.ts';

describe('MAINT-11: warranty', () => {
  const today = '2026-12-12';

  it('AC2 a warranty ending within 30 days is expiring, on the 30th day too', () => {
    expect(warrantyState('2026-12-12', today)).toBe('expiring');
    expect(warrantyState('2027-01-11', today)).toBe('expiring');
    expect(warrantyState('2027-01-12', today)).toBeNull();
  });

  it('AC3 a past warranty is expired', () => {
    expect(warrantyState('2026-12-11', today)).toBe('expired');
    expect(warrantyState(null, today)).toBeNull();
  });
});
