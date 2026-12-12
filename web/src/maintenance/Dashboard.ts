import type { MaintTask } from '@abodenestly/contract';
import { liveTasks } from './Tasks.ts';

export type DashboardSections = { overdue: MaintTask[]; thisMonth: MaintTask[]; upcoming: MaintTask[] };

/**
 * DESIGN E1: overdue means `next_due` before today; due this month is today and the rest of the current month;
 * upcoming is everything later. A task with no date is in none of them (it is still on the task list).
 * Dates are `YYYY-MM-DD`, so comparing strings compares days.
 */
export function dashboardSections(tasks: MaintTask[], today: string): DashboardSections {
  const month = today.slice(0, 7);
  const out: DashboardSections = { overdue: [], thisMonth: [], upcoming: [] };
  for (const t of liveTasks(tasks)) {
    if (!t.next_due) continue;
    if (t.next_due < today) out.overdue.push(t);
    else if (t.next_due.slice(0, 7) === month) out.thisMonth.push(t);
    else out.upcoming.push(t);
  }
  return out;
}

/** What E1 shows: no tasks and no assets, tasks with nothing late or due this month, or the sections. */
export type DashboardState = 'empty' | 'nothing-due' | 'populated';

export function dashboardState(sections: DashboardSections, taskCount: number, assetCount: number): DashboardState {
  if (taskCount === 0 && assetCount === 0) return 'empty';
  if (sections.overdue.length === 0 && sections.thisMonth.length === 0) return 'nothing-due';
  return 'populated';
}
