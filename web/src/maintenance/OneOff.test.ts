import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { openHouseholdDb } from '../sync/db.ts';
import { formRule, newTaskForm, rollNextDue, saveTask, scheduleLine, taskFormOf, validateTask } from './Tasks.ts';

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-04: one-off tasks', () => {
  const oneOff = { ...newTaskForm('2026-12-11'), title: 'Fix fence', preset: 'oneoff' as const, nextDue: '2027-02-03' };

  it('AC1 a one-off has no rule and needs only a title and a date', () => {
    expect(formRule(oneOff)).toBeNull();
    expect(validateTask(oneOff)).toEqual({});
    expect(validateTask({ ...oneOff, interval: 'junk' })).toEqual({});
    expect(validateTask({ ...oneOff, nextDue: '' })).toEqual({ nextDue: 'date' });
  });

  it('AC1 saving queues rrule null and next_due as the chosen date', async () => {
    const db = await openHouseholdDb('h1');
    const id = await saveTask(db, { uuid: () => 'm1', now: () => '2026-12-11T10:00:00.000Z' }, { householdId: 'h1', form: oneOff });
    const queued = (await db.outbox.toArray()).map((r) => r.payload as { table: string; row_id: string; data: Record<string, unknown> });
    expect(queued).toHaveLength(1);
    expect(queued[0]).toMatchObject({ table: 'maint_task', row_id: id, data: { title: 'Fix fence', rrule: null, next_due: '2027-02-03' } });
    expect((await db.maint_task.get(id))?.rrule).toBeNull();
    await db.close();
  });

  it('AC1 editing a recurring task into a one-off clears its rule, and back again writes one', async () => {
    const db = await openHouseholdDb('h1');
    const deps = { uuid: () => crypto.randomUUID(), now: () => '2026-12-11T10:00:00.000Z' };
    const id = await saveTask(db, deps, { householdId: 'h1', form: { ...oneOff, preset: 'monthly' } });
    expect((await db.maint_task.get(id))?.rrule).toBe('FREQ=MONTHLY');
    await saveTask(db, deps, { householdId: 'h1', id, form: oneOff });
    expect((await db.maint_task.get(id))?.rrule).toBeNull();
    expect(taskFormOf((await db.maint_task.get(id))!).preset).toBe('oneoff');
    await db.close();
  });

  it('AC2 a one-off shows "One-off · due …", never a repeating line', () => {
    expect(scheduleLine({ rrule: null, next_due: '2027-02-03' }, '2026-12-11', 'en-GB')).toBe('One-off · due 3 Feb 2027');
    expect(scheduleLine({ rrule: null, next_due: '2026-12-20' }, '2026-12-11', 'en-GB')).toBe('One-off · due 20 Dec');
    expect(scheduleLine({ rrule: null, next_due: null }, '2026-12-11')).toBe('One-off');
  });

  it('AC3 finishing a one-off leaves its date alone, finishing a recurring one rolls it like the server', () => {
    expect(rollNextDue({ rrule: null, next_due: '2027-02-03' }, '2027-02-10')).toBe('2027-02-03');
    expect(rollNextDue({ rrule: null, next_due: null }, '2027-02-10')).toBeNull();
    expect(rollNextDue({ rrule: 'FREQ=MONTHLY', next_due: '2027-02-03' }, '2027-02-01')).toBe('2027-03-03');
    expect(rollNextDue({ rrule: 'FREQ=MONTHLY', next_due: '2027-02-03' }, '2027-05-20')).toBe('2027-06-03');
    expect(rollNextDue({ rrule: 'FREQ=MONTHLY', next_due: '2027-01-31' }, '2027-01-31')).toBe('2027-03-31');
    expect(rollNextDue({ rrule: 'FREQ=WEEKLY;INTERVAL=2', next_due: null }, '2027-02-01')).toBe('2027-02-15');
    expect(rollNextDue({ rrule: 'FREQ=WEEKLY;BYDAY=MO', next_due: '2027-02-01' }, '2027-02-01')).toBeNull();
  });
});
