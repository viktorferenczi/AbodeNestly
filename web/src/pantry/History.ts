import type { MovementReason, Mutation, PantryMovement } from '@abodenestly/contract';
import type { MemberRow } from '../core/api/apiClient.ts';
import { memberName } from '../core/Members.ts';
import { round3 } from '../lib/quantity.ts';

/** DESIGN D2 History: how many rows one page shows. */
export const HISTORY_PAGE = 20;

export type HistoryRow = {
  id: string;
  created_at: string;
  delta: number;
  reason: MovementReason;
  /** "You", a member's name, or "Member" when the actor is unknown. */
  who: string;
  /** Queued here and not yet pulled back from the server. */
  pending: boolean;
};

/** A queued or failed outbox row; only its mutation payload matters here. */
export type QueuedChange = { table: string; op: string; payload: unknown };

const REASON_WORD: Record<MovementReason, string> = {
  added: 'Added',
  used: 'Used',
  restocked: 'Restocked',
  discarded: 'Discarded',
  adjusted: 'Adjusted',
};
export const reasonWord = (r: MovementReason): string => REASON_WORD[r];

/** "+2 pcs", "−0.5 kg": a real minus sign, at most 3 decimals like the stepper. */
export function deltaLabel(delta: number, unit: string | null): string {
  const n = new Intl.NumberFormat(undefined, { maximumFractionDigits: 3 }).format(Math.abs(round3(delta)));
  const sign = delta < 0 ? '−' : '+';
  return unit ? `${sign}${n} ${unit}` : `${sign}${n}`;
}

type DeltaMutation = Extract<Mutation, { op: 'delta' }>;

function queuedDelta(change: QueuedChange, itemId: string): DeltaMutation | null {
  if (change.table !== 'pantry_item' || change.op !== 'delta') return null;
  const m = change.payload as DeltaMutation;
  return m.row_id === itemId ? m : null;
}

/**
 * The item's usage history, newest first. Pulled movements win over a queued change with the same id (the server
 * keeps the mutation's id as the movement id), so a change that just synced shows once.
 */
export function historyRows(
  pulled: readonly PantryMovement[],
  queued: readonly QueuedChange[],
  itemId: string,
  members: readonly MemberRow[] | null,
  myUserId: string | null,
): HistoryRow[] {
  const seqById = new Map<string, number>();
  const rows = new Map<string, HistoryRow>();
  for (const q of queued) {
    const m = queuedDelta(q, itemId);
    if (!m) continue;
    rows.set(m.id, { id: m.id, created_at: m.client_ts, delta: m.data.delta, reason: m.data.reason, who: 'You', pending: true });
    seqById.set(m.id, Number.MAX_SAFE_INTEGER);
  }
  for (const p of pulled) {
    if (p.pantry_item_id !== itemId || p.deleted_at) continue;
    const member = p.actor_id ? members?.find((r) => r.member.user_id === p.actor_id) : undefined;
    const who = p.actor_id && p.actor_id === myUserId ? 'You' : member ? memberName(member) : 'Member';
    rows.set(p.id, { id: p.id, created_at: p.created_at, delta: p.delta, reason: p.reason, who, pending: false });
    seqById.set(p.id, p.sync_seq);
  }
  return [...rows.values()].sort(
    (a, b) =>
      b.created_at.localeCompare(a.created_at) || (seqById.get(b.id) ?? 0) - (seqById.get(a.id) ?? 0) || b.id.localeCompare(a.id),
  );
}
