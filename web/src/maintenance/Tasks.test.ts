import type { MaintTask } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { describeRule, formRule, liveTasks, newTaskForm, parseRule, presetOf, ruleString, saveTask, scheduleLine, stepDate, taskFormOf, validateTask } from './Tasks.ts';

const task = (id: string, over: Partial<MaintTask> = {}) =>
  ({
    id, household_id: 'h1', house_id: null, asset_id: null, title: id, description: null, rrule: null, next_due: null, assigned_to: null,
    season: null, deleted_at: null, created_at: '2026-01-01T00:00:00Z', updated_at: '2026-01-01T00:00:00Z', sync_seq: 1, ...over,
  }) as MaintTask;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-03: recurrence rules', () => {
  it('AC1 the presets are RFC 5545 values', () => {
    const rule = (preset: Parameters<typeof formRule>[0]['preset']) => ruleString(formRule({ preset, interval: '2', unit: 'WEEKLY' })!);
    expect([rule('weekly'), rule('monthly'), rule('every3'), rule('twice'), rule('yearly')]).toEqual([
      'FREQ=WEEKLY', 'FREQ=MONTHLY', 'FREQ=MONTHLY;INTERVAL=3', 'FREQ=MONTHLY;INTERVAL=6', 'FREQ=YEARLY',
    ]);
  });

  it('AC2 a custom interval and unit become that RRULE, and only a whole number from 1 to 999 counts', () => {
    expect(ruleString(formRule({ preset: 'custom', interval: '2', unit: 'WEEKLY' })!)).toBe('FREQ=WEEKLY;INTERVAL=2');
    expect(ruleString(formRule({ preset: 'custom', interval: '45', unit: 'DAILY' })!)).toBe('FREQ=DAILY;INTERVAL=45');
    expect(ruleString(formRule({ preset: 'custom', interval: '1', unit: 'YEARLY' })!)).toBe('FREQ=YEARLY');
    for (const bad of ['', '0', '1.5', '-2', 'x', '1000']) expect(formRule({ preset: 'custom', interval: bad, unit: 'DAILY' })).toBeNull();
  });

  it('reads back what it writes, and gives up on rules it does not write', () => {
    expect(parseRule('FREQ=MONTHLY;INTERVAL=3')).toEqual({ freq: 'MONTHLY', interval: 3 });
    expect(parseRule('FREQ=WEEKLY')).toEqual({ freq: 'WEEKLY', interval: 1 });
    expect(parseRule('FREQ=WEEKLY;BYDAY=MO')).toBeNull();
    expect(parseRule('FREQ=HOURLY')).toBeNull();
    expect(parseRule(null)).toBeNull();
    expect(presetOf(parseRule('FREQ=MONTHLY;INTERVAL=6'))).toBe('twice');
    expect(presetOf(parseRule('FREQ=DAILY;INTERVAL=10'))).toBe('custom');
  });

  it('steps a date by the rule, keeping the day or the last day of a short month', () => {
    expect(stepDate('2026-12-11', { freq: 'WEEKLY', interval: 2 })).toBe('2026-12-25');
    expect(stepDate('2026-12-11', { freq: 'MONTHLY', interval: 3 })).toBe('2027-03-11');
    expect(stepDate('2027-01-31', { freq: 'MONTHLY', interval: 1 })).toBe('2027-02-28');
    expect(stepDate('2028-02-29', { freq: 'YEARLY', interval: 1 })).toBe('2029-02-28');
    expect(stepDate('2026-12-30', { freq: 'DAILY', interval: 5 })).toBe('2027-01-04');
  });

  it('AC3 the schedule line is "Every … · next …"', () => {
    expect(describeRule({ freq: 'MONTHLY', interval: 3 })).toBe('Every 3 months');
    expect(describeRule({ freq: 'WEEKLY', interval: 1 })).toBe('Every week');
    expect(scheduleLine({ rrule: 'FREQ=MONTHLY;INTERVAL=3', next_due: '2026-03-12' }, '2026-01-05', 'en-GB')).toBe('Every 3 months · next 12 Mar');
    expect(scheduleLine({ rrule: 'FREQ=YEARLY', next_due: '2028-03-12' }, '2026-01-05', 'en-GB')).toBe('Every year · next 12 Mar 2028');
    expect(scheduleLine({ rrule: 'FREQ=WEEKLY;BYDAY=MO', next_due: null }, '2026-01-05')).toBe('Repeats (FREQ=WEEKLY;BYDAY=MO)');
  });

  it('needs a title, a readable schedule and a due date', () => {
    const form = newTaskForm('2026-12-11');
    expect(form).toMatchObject({ preset: 'monthly', nextDue: '2027-01-11' });
    expect(validateTask(form)).toEqual({ title: 'empty' });
    expect(validateTask({ ...form, title: 'Filter', nextDue: '' })).toEqual({ nextDue: 'date' });
    expect(validateTask({ ...form, title: 'Filter', preset: 'custom', interval: '0' })).toEqual({ interval: 'interval' });
    expect(validateTask({ ...form, title: 'Filter' })).toEqual({});
  });

  it('lists live tasks by due date, undated last', () => {
    const out = liveTasks([task('c'), task('b', { next_due: '2027-02-01' }), task('a', { next_due: '2027-01-01' }), task('x', { deleted_at: 'y' })]);
    expect(out.map((t) => t.id)).toEqual(['a', 'b', 'c']);
  });

  it('the form shows a stored task back', () => {
    expect(taskFormOf(task('a', { rrule: 'FREQ=DAILY;INTERVAL=10', next_due: '2027-01-01', asset_id: 'k' }))).toMatchObject({ preset: 'custom', interval: '10', unit: 'DAILY', nextDue: '2027-01-01', assetId: 'k' });
  });

  it('AC4 offline: a new task is queued with its rule and date, and shows the next date from the local rule', async () => {
    const db = await openHouseholdDb('h1');
    const ids = ['t1', 'm1', 'm2'];
    const deps = { uuid: () => ids.shift()!, now: () => '2026-12-11T10:00:00.000Z' };
    const form = { ...newTaskForm('2026-12-11'), title: 'Service boiler', preset: 'every3' as const, nextDue: '2027-03-11' };
    const id = await saveTask(db, deps, { householdId: 'h1', form });
    const queue = (await db.outbox.toArray()).map((r) => r.payload as { table: string; row_id: string; data: Record<string, unknown> });
    expect(queue).toHaveLength(1);
    expect(queue[0]).toMatchObject({ table: 'maint_task', row_id: id, data: { title: 'Service boiler', rrule: 'FREQ=MONTHLY;INTERVAL=3', next_due: '2027-03-11' } });
    const stored = (await db.maint_task.get(id))!;
    expect(scheduleLine(stored, '2026-12-11', 'en-GB')).toBe('Every 3 months · next 11 Mar 2027');
    await saveTask(db, deps, { householdId: 'h1', id, form: { ...form, preset: 'weekly', nextDue: '2026-12-18' } });
    expect((await db.maint_task.get(id))?.rrule).toBe('FREQ=WEEKLY');
    await db.close();
  });
});
