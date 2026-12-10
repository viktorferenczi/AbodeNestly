import type { Queryable } from './queryable.ts';

// X6: the household feed sentence ("Anna checked off Milk"), written on the server as the action is accepted
// (SPEC §9 X6, CORE-08). The row is inserted as the caller, so activity_insert (member, actor = auth.uid()) applies.

export type ActivityModule = 'core' | 'shopping' | 'pantry' | 'maintenance';

export interface ActivityEvent {
  module: ActivityModule;
  entity: string; // table name
  entityId: string;
  action: 'checked' | 'used' | 'added' | 'done' | 'joined';
  // What the actor did, without the actor: "checked off Milk", "joined the household".
  what: string;
}

const MAX_SUBJECT = 80;
const FALLBACK_NAME = 'Someone';

// A name the actor typed goes into a sentence other members read, so it is trimmed to one line of bounded length.
export function clip(text: string, max = MAX_SUBJECT): string {
  const one = text.replace(/\s+/g, ' ').trim();
  return one.length <= max ? one : `${one.slice(0, max - 1).trimEnd()}…`;
}

export const activitySummary = (actor: string | null | undefined, what: string): string =>
  `${clip(actor ?? '', 40) || FALLBACK_NAME} ${what}`;

export const checkedOff = (item: string): string => `checked off ${clip(item)}`;
export const usedFood = (item: string): string => `used ${clip(item)}`;
export const addedFood = (item: string): string => `added ${clip(item)}`;
export const finishedTask = (title: string): string => `finished ${clip(title)}`;
export const JOINED = 'joined the household';

// The caller's display name, or null when they have no profile. Read as the caller: profile_self allows it.
export async function actorName(client: Queryable): Promise<string | null> {
  const { rows } = await client.query('select display_name from profile where id = auth.uid()');
  return typeof rows[0]?.display_name === 'string' ? rows[0].display_name : null;
}

export async function recordActivity(client: Queryable, householdId: string, event: ActivityEvent): Promise<void> {
  const summary = activitySummary(await actorName(client), event.what);
  await client.query(
    'insert into activity (household_id, actor_id, module, entity, entity_id, action, summary) values ($1, auth.uid(), $2, $3, $4, $5, $6)',
    [householdId, event.module, event.entity, event.entityId, event.action, summary],
  );
}

// MAINT-05-api calls this when it writes the log row that finishes a task, and sync calls it for a maint_log row a client
// creates. Nothing is written when the task is not visible to the caller.
export async function recordTaskDone(client: Queryable, householdId: string, taskId: string): Promise<void> {
  const { rows } = await client.query('select title from maint_task where id = $1 and household_id = $2', [taskId, householdId]);
  if (typeof rows[0]?.title !== 'string') return;
  await recordActivity(client, householdId, {
    module: 'maintenance',
    entity: 'maint_task',
    entityId: taskId,
    action: 'done',
    what: finishedTask(rows[0].title),
  });
}
