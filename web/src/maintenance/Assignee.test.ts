import type { MaintTask } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import type { MemberRow } from '../core/api/apiClient.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { assigneeOf, reminderNote } from './Assignee.ts';
import { newTaskForm, saveTask, taskFormOf } from './Tasks.ts';

const members = [
  { member: { user_id: 'u1', household_id: 'h1', role: 'owner' }, profile: { display_name: 'Ada Lovelace', avatar_path: null } },
  { member: { user_id: 'u2', household_id: 'h1', role: 'member' }, profile: { display_name: 'Bo', avatar_path: null } },
] as MemberRow[];

type Queued = { table: string; row_id: string; data: Record<string, unknown> };
const outbox = async (db: Awaited<ReturnType<typeof openHouseholdDb>>) => (await db.outbox.toArray()).map((r) => r.payload as Queued);
const mdeps = () => ({ uuid: () => 'm1', now: () => '2026-12-12T10:00:00.000Z' });

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-15: assign a task', () => {
  it('AC1 saving a new task writes the chosen member as assigned_to', async () => {
    const db = await openHouseholdDb('h1');
    const id = await saveTask(db, mdeps(), { householdId: 'h1', form: { ...newTaskForm('2026-12-12'), title: 'Bleed radiators', assignedTo: 'u2' } });
    expect((await db.maint_task.get(id))?.assigned_to).toBe('u2');
    expect((await outbox(db))[0]?.data).toMatchObject({ assigned_to: 'u2' });
  });

  it('AC2 clearing the assignee writes null', async () => {
    const db = await openHouseholdDb('h1');
    const id = await saveTask(db, mdeps(), { householdId: 'h1', form: { ...newTaskForm('2026-12-12'), title: 'Bleed radiators', assignedTo: 'u2' } });
    const t = (await db.maint_task.get(id)) as MaintTask;
    expect(taskFormOf(t).assignedTo).toBe('u2');
    await saveTask(db, mdeps(), { householdId: 'h1', id, form: { ...taskFormOf(t), assignedTo: '' } });
    expect((await db.maint_task.get(id))?.assigned_to).toBeNull();
    expect((await outbox(db)).at(-1)?.data).toMatchObject({ assigned_to: null });
  });

  it('names the assignee and who gets the reminder', () => {
    const a = assigneeOf({ assigned_to: 'u1' }, 'u1', members);
    expect(a).toEqual({ userId: 'u1', name: 'Ada Lovelace', initials: 'AL', isMe: true });
    expect(reminderNote(a)).toBe('The reminder goes only to you.');
    expect(reminderNote(assigneeOf({ assigned_to: 'u2' }, 'u1', members))).toBe('The reminder goes only to Bo.');
    expect(reminderNote(assigneeOf({ assigned_to: null }, 'u1', members))).toBe('The reminder goes to everyone in the household.');
    expect(assigneeOf({ assigned_to: 'gone' }, 'u1', members)).toMatchObject({ name: 'Member', initials: '?' });
  });
});
