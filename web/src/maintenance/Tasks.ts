import type { MaintTask } from '@abodenestly/contract';
import { isISODate } from '../lib/dates.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

export type Freq = 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'YEARLY';
export type Rule = { freq: Freq; interval: number };

/** DESIGN A6 RRulePicker presets, then Custom (interval + unit). */
export const PRESETS = {
  weekly: { label: 'Weekly', rule: { freq: 'WEEKLY', interval: 1 } },
  monthly: { label: 'Monthly', rule: { freq: 'MONTHLY', interval: 1 } },
  every3: { label: 'Every 3 months', rule: { freq: 'MONTHLY', interval: 3 } },
  twice: { label: 'Twice a year', rule: { freq: 'MONTHLY', interval: 6 } },
  yearly: { label: 'Yearly', rule: { freq: 'YEARLY', interval: 1 } },
} as const satisfies Record<string, { label: string; rule: Rule }>;
/** `oneoff` is a task with no rule: one date, and finishing it does not reschedule it (MAINT-04). */
export type PresetKey = keyof typeof PRESETS | 'custom' | 'oneoff';

export const UNITS: { freq: Freq; label: string; one: string; many: string }[] = [
  { freq: 'DAILY', label: 'Days', one: 'day', many: 'days' },
  { freq: 'WEEKLY', label: 'Weeks', one: 'week', many: 'weeks' },
  { freq: 'MONTHLY', label: 'Months', one: 'month', many: 'months' },
  { freq: 'YEARLY', label: 'Years', one: 'year', many: 'years' },
];

export const MAX_INTERVAL = 999;

/** RFC 5545 value, e.g. `FREQ=MONTHLY;INTERVAL=3`. An interval of 1 is left out, as the RFC defaults to it. */
export const ruleString = (r: Rule): string => (r.interval > 1 ? `FREQ=${r.freq};INTERVAL=${r.interval}` : `FREQ=${r.freq}`);

/** Reads back the subset this client writes; anything else (BYDAY, COUNT, ...) is null and shown as stored. */
export function parseRule(rrule: string | null): Rule | null {
  if (!rrule) return null;
  const parts = Object.fromEntries(rrule.split(';').map((p) => p.split('=') as [string, string]));
  const known = Object.keys(parts).every((k) => k === 'FREQ' || k === 'INTERVAL');
  const freq = UNITS.find((u) => u.freq === parts.FREQ)?.freq;
  const interval = parts.INTERVAL === undefined ? 1 : Number(parts.INTERVAL);
  if (!known || !freq || !Number.isInteger(interval) || interval < 1) return null;
  return { freq, interval };
}

/** "Every week", "Every 3 months", "Every 2 weeks". */
export function describeRule(rule: Rule): string {
  const unit = UNITS.find((u) => u.freq === rule.freq)!;
  return rule.interval === 1 ? `Every ${unit.one}` : `Every ${rule.interval} ${unit.many}`;
}

/** The preset a stored rule equals, else Custom. */
export function presetOf(rule: Rule | null): PresetKey {
  const hit = (Object.keys(PRESETS) as (keyof typeof PRESETS)[]).find((k) => PRESETS[k].rule.freq === rule?.freq && PRESETS[k].rule.interval === rule?.interval);
  return hit ?? 'custom';
}

const pad = (n: number) => String(n).padStart(2, '0');
const iso = (d: Date) => `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())}`;

/** One step of the rule after `from`. A month step keeps the day, or the month's last day when it has no such day (31 Jan + 1 month = 28 Feb). */
export function stepDate(from: string, rule: Rule): string {
  const d = new Date(`${from}T00:00:00Z`);
  if (rule.freq === 'DAILY') d.setUTCDate(d.getUTCDate() + rule.interval);
  else if (rule.freq === 'WEEKLY') d.setUTCDate(d.getUTCDate() + 7 * rule.interval);
  else {
    const day = d.getUTCDate();
    const months = rule.freq === 'MONTHLY' ? rule.interval : 12 * rule.interval;
    d.setUTCDate(1);
    d.setUTCMonth(d.getUTCMonth() + months);
    const last = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 0)).getUTCDate();
    d.setUTCDate(Math.min(day, last));
  }
  return iso(d);
}

/** "12 Mar", or "12 Mar 2028" when not this year. A date-only value is read as UTC so no zone shifts the day. */
export function shortDay(dateISO: string, today: string, locale?: string): string {
  const sameYear = dateISO.slice(0, 4) === today.slice(0, 4);
  return new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'short', ...(sameYear ? {} : { year: 'numeric' }), timeZone: 'UTC' }).format(new Date(`${dateISO}T00:00:00Z`));
}

/** DESIGN E3 schedule line: "Every 3 months · next 12 Mar". A rule this client cannot read is shown as stored. */
export function scheduleLine(task: Pick<MaintTask, 'rrule' | 'next_due'>, today: string, locale?: string): string {
  const rule = parseRule(task.rrule);
  const every = rule ? describeRule(rule) : `Repeats (${task.rrule})`;
  if (!task.rrule) return task.next_due ? `One-off · due ${shortDay(task.next_due, today, locale)}` : 'One-off';
  return task.next_due ? `${every} · next ${shortDay(task.next_due, today, locale)}` : every;
}

/** What the sheet edits, as typed. */
export type TaskForm = {
  title: string;
  assetId: string;
  preset: PresetKey;
  /** Custom only, as typed. */
  interval: string;
  unit: Freq;
  /** `YYYY-MM-DD`: when a recurring task is next due, or the day a one-off is due. */
  nextDue: string;
  description: string;
  /** A member's user id, or empty for nobody in particular (MAINT-15). */
  assignedTo: string;
};

/** A new task starts monthly, first due one period from today. */
export const newTaskForm = (today: string): TaskForm => ({
  title: '',
  assetId: '',
  preset: 'monthly',
  interval: '2',
  unit: 'WEEKLY',
  nextDue: stepDate(today, PRESETS.monthly.rule),
  description: '',
  assignedTo: '',
});

export function taskFormOf(t: MaintTask): TaskForm {
  const rule = parseRule(t.rrule);
  return {
    title: t.title,
    assetId: t.asset_id ?? '',
    preset: t.rrule == null ? 'oneoff' : presetOf(rule),
    interval: String(rule?.interval ?? 2),
    unit: rule?.freq ?? 'WEEKLY',
    nextDue: t.next_due ?? '',
    description: t.description ?? '',
    assignedTo: t.assigned_to ?? '',
  };
}

/** The rule the form describes, or null for a one-off or while a custom interval is not a whole number from 1 to 999. */
export function formRule(f: Pick<TaskForm, 'preset' | 'interval' | 'unit'>): Rule | null {
  if (f.preset === 'oneoff') return null;
  if (f.preset !== 'custom') return PRESETS[f.preset].rule;
  const n = f.interval.trim();
  if (!/^\d+$/.test(n) || Number(n) < 1 || Number(n) > MAX_INTERVAL) return null;
  return { freq: f.unit, interval: Number(n) };
}

export type TaskProblems = { title?: 'empty'; interval?: 'interval'; nextDue?: 'date' };

/** SPEC §8: the title is required. A recurring task also needs a valid custom interval and the date it is next due. */
export function validateTask(f: TaskForm): TaskProblems {
  const out: TaskProblems = {};
  if (!f.title.trim()) out.title = 'empty';
  if (f.preset !== 'oneoff' && !formRule(f)) out.interval = 'interval';
  if (!isISODate(f.nextDue.trim())) out.nextDue = 'date';
  return out;
}

const byDue = (a: MaintTask, b: MaintTask) =>
  (a.next_due ?? '9999-12-31').localeCompare(b.next_due ?? '9999-12-31') || a.title.localeCompare(b.title, undefined, { sensitivity: 'base' }) || a.id.localeCompare(b.id);

/** Live tasks, soonest due first; a task with no date goes last. */
export const liveTasks = (rows: MaintTask[]): MaintTask[] => rows.filter((t) => t.deleted_at == null).sort(byDue);

const orNull = (s: string) => (s.trim() === '' ? null : s.trim());

/** The server owns updated_at and sync_seq; the local row carries placeholders until the next pull replaces it. */
export async function saveTask(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; id?: string; form: TaskForm },
): Promise<string> {
  const f = input.form;
  const rule = formRule(f);
  if (!rule && f.preset !== 'oneoff') throw new Error('invalid schedule');
  const fields = { title: f.title.trim(), asset_id: orNull(f.assetId), assigned_to: orNull(f.assignedTo), description: orNull(f.description), rrule: rule ? ruleString(rule) : null, next_due: f.nextDue.trim() };
  if (input.id) {
    await mutate(db, deps).patch('maint_task', input.id, fields);
    return input.id;
  }
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  const row: MaintTask = { id, household_id: input.householdId, house_id: null, season: null, ...fields, deleted_at: null, created_at: now, updated_at: now, sync_seq: 0 };
  await mutate(db, deps).upsert('maint_task', row);
  return id;
}

const DAY_MS = 86_400_000;
const dayMs = (iso: string) => Date.parse(`${iso}T00:00:00Z`);

/** The k-th date of the series anchored on `anchor`, or null when the period has no such day (RFC 5545 skips it: a monthly rule on the 31st has no February). */
function occurrence(anchor: string, rule: Rule, k: number): string | null {
  if (rule.freq === 'DAILY' || rule.freq === 'WEEKLY') return iso(new Date(dayMs(anchor) + k * rule.interval * (rule.freq === 'WEEKLY' ? 7 : 1) * DAY_MS));
  const a = new Date(`${anchor}T00:00:00Z`);
  const months = k * rule.interval * (rule.freq === 'YEARLY' ? 12 : 1);
  const d = new Date(Date.UTC(a.getUTCFullYear(), a.getUTCMonth() + months, a.getUTCDate()));
  return d.getUTCDate() === a.getUTCDate() ? iso(d) : null;
}

/**
 * The due date a task has once it is finished on `doneAt`, the same rule as the server (`api/_lib/recurrence.ts`, MAINT-05)
 * so an offline save shows the date the server will confirm. A one-off keeps its date. A recurring task moves to the first
 * date of its series (anchored on the current due date, or the done date when it has none) that is after both the current
 * due date and the done date, and at least a day after it. Only rules this client writes are read; anything else is null
 * ("unknown, wait for the server").
 */
export function rollNextDue(task: Pick<MaintTask, 'rrule' | 'next_due'>, doneAt: string): string | null {
  if (!task.rrule) return task.next_due;
  const rule = parseRule(task.rrule);
  if (!rule) return null;
  const anchor = task.next_due ?? doneAt;
  const after = Math.max(dayMs(anchor), dayMs(doneAt));
  for (let k = 1; k < 20_000; k++) {
    const next = occurrence(anchor, rule, k);
    if (next && dayMs(next) > after) return next;
  }
  return null;
}
