import type { MaintTask } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { dashboardSections, dashboardState } from './Dashboard.ts';

const task = (id: string, next_due: string | null, over: Partial<MaintTask> = {}) =>
  ({ id, household_id: 'h1', title: id, rrule: null, next_due, deleted_at: null, ...over }) as MaintTask;
const ids = (ts: MaintTask[]) => ts.map((t) => t.id);

describe('MAINT-07: dashboard sections', () => {
  const today = '2026-12-12';

  it('AC1 a date before today is overdue; today is not', () => {
    const s = dashboardSections([task('old', '2026-12-11'), task('today', '2026-12-12'), task('older', '2026-01-02')], today);
    expect(ids(s.overdue)).toEqual(['older', 'old']);
    expect(ids(s.thisMonth)).toEqual(['today']);
  });

  it('AC2 the rest of the month is due this month, later is upcoming', () => {
    const s = dashboardSections([task('a', '2026-12-31'), task('b', '2027-01-01'), task('c', '2027-12-12')], today);
    expect(ids(s.thisMonth)).toEqual(['a']);
    expect(ids(s.upcoming)).toEqual(['b', 'c']);
  });

  it('skips deleted tasks and tasks with no date', () => {
    const s = dashboardSections([task('x', null), task('y', '2026-12-20', { deleted_at: 'z' })], today);
    expect(s).toEqual({ overdue: [], thisMonth: [], upcoming: [] });
  });

  it('works out the state', () => {
    const none = { overdue: [], thisMonth: [], upcoming: [] };
    expect(dashboardState(none, 0, 0)).toBe('empty');
    expect(dashboardState(none, 0, 2)).toBe('nothing-due');
    expect(dashboardState({ ...none, upcoming: [task('u', '2027-05-01')] }, 1, 0)).toBe('nothing-due');
    expect(dashboardState({ ...none, overdue: [task('o', '2020-01-01')] }, 1, 0)).toBe('populated');
  });
});
