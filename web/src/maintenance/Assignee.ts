import type { MaintTask } from '@abodenestly/contract';
import type { MemberRow } from '../core/api/apiClient.ts';
import { initials, memberName } from '../core/Members.ts';

export type Assignee = { userId: string; name: string; initials: string; isMe: boolean };

/** The member a task is assigned to, or null when it is for everyone. A member the device cannot name is shown as "Member". */
export function assigneeOf(task: Pick<MaintTask, 'assigned_to'>, me: string | null, members: MemberRow[]): Assignee | null {
  const id = task.assigned_to;
  if (!id) return null;
  const row = members.find((m) => m.member.user_id === id);
  const name = row ? memberName(row) : 'Member';
  return { userId: id, name, initials: initials(name === 'Member' ? undefined : name), isMe: id === me };
}

/** DESIGN E3: who the reminder goes to. An assigned task reminds only that member (MAINT-08-db). */
export function reminderNote(a: Assignee | null): string {
  return a ? `The reminder goes only to ${a.isMe ? 'you' : a.name}.` : 'The reminder goes to everyone in the household.';
}
