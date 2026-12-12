import type { MaintLog } from '@abodenestly/contract';
import type { MemberRow } from '../core/api/apiClient.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';
import { doneInput, validateDone, type DoneForm, type DoneProblems } from './MarkDone.ts';

/** How long Delete can be undone before the soft delete is written (DESIGN A6). */
export const UNDO_MS = 5000;

/** Newest first: by the day it was done, then by when it was entered. */
export const liveLogs = (rows: MaintLog[]): MaintLog[] =>
  rows.filter((r) => r.deleted_at == null).sort((a, b) => b.done_at.localeCompare(a.done_at) || b.created_at.localeCompare(a.created_at));

/** The year of a log's day, for the E6 filter. */
export const yearOf = (log: MaintLog): string => log.done_at.slice(0, 4);

export const logYears = (logs: MaintLog[]): string[] => [...new Set(logs.map(yearOf))].sort((a, b) => b.localeCompare(a));

export type LogFilter = { assetId: string; year: string };

export const filterLogs = (logs: MaintLog[], f: LogFilter): MaintLog[] =>
  logs.filter((l) => (!f.assetId || l.asset_id === f.assetId) && (!f.year || yearOf(l) === f.year));

/** The fields E7 lets a person correct: the same ones as the mark-done sheet. */
export type LogForm = DoneForm;

export const logFormOf = (l: MaintLog): LogForm => ({
  doneAt: l.done_at,
  doneBy: l.done_by ?? '',
  contractorId: l.contractor_id ?? '',
  cost: l.cost == null ? '' : String(l.cost),
  notes: l.notes ?? '',
});

export const validateLog = (f: LogForm): DoneProblems => validateDone(f);

/** The display name of who did it: "Me" for the signed-in person, the member's name, or nothing. */
export function whoName(userId: string | null, me: string | null, members: MemberRow[]): string | null {
  if (!userId) return null;
  if (userId === me) return 'Me';
  return members.find((m) => m.member.user_id === userId)?.profile?.display_name ?? 'Member';
}

/** Saves only the edited columns, so a change on another device to another column survives (SPEC §6.3). */
export async function saveLog(db: HouseholdDb, deps: Partial<MutateDeps>, input: { id: string; form: LogForm }): Promise<void> {
  const body = doneInput(input.form);
  await mutate(db, deps).patch('maint_log', input.id, {
    done_at: body.done_at,
    done_by: body.done_by ?? null,
    contractor_id: body.contractor_id ?? null,
    cost: body.cost ?? null,
    notes: body.notes ?? null,
  });
}

/** Soft delete: the row keeps its id and gets `deleted_at` (SPEC §6.3). */
export const deleteLog = (db: HouseholdDb, deps: Partial<MutateDeps>, id: string): Promise<void> => mutate(db, deps).remove('maint_log', id);

export const money = (value: number, currency: string): string => {
  try {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency }).format(value);
  } catch {
    return String(value);
  }
};
