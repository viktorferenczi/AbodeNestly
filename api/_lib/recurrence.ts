import rrulePkg from 'rrule';
import { ApiError } from './errors.ts';

// rrule ships CommonJS, so Node's ESM loader exposes only the default export.
const { RRule } = rrulePkg;

const DAY_MS = 86_400_000;
const toDay = (iso: string): number => Date.parse(`${iso}T00:00:00Z`);
const fromDay = (ms: number): string => new Date(ms).toISOString().slice(0, 10);

// The date a recurring task is due next after it was finished on `doneAt` (MAINT-05).
// The series is anchored on the current due date (the done date when the task has none), so finishing a job a bit
// early or late keeps the rhythm of the rule. The result is the first date of the series after both the current due
// date and the done date: doing a job early does not skip the occurrence it was early for, and a job done late jumps
// to the next occurrence that is still ahead, never a date already in the past. All dates are days in UTC.
// null when the rule has no occurrence left (COUNT or UNTIL reached). RFC 5545 skips an occurrence that does not exist
// (a monthly rule anchored on the 31st skips the shorter months).
export function nextDue(rrule: string, currentDue: string | null, doneAt: string): string | null {
  const anchor = toDay(currentDue ?? doneAt);
  const after = Math.max(anchor, toDay(doneAt));
  let rule: InstanceType<typeof RRule>;
  try {
    rule = new RRule({ ...RRule.fromString(rrule).origOptions, dtstart: new Date(anchor) });
  } catch {
    throw new ApiError(400, 'validation', 'The task has an invalid recurrence rule');
  }
  const next = rule.after(new Date(after), false);
  // Guard against a rule that repeats within the day (HOURLY and finer): the due date is a date, so move at least a day.
  return next ? fromDay(Math.max(next.getTime(), after + DAY_MS)) : null;
}
