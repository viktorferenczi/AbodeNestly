import type { PantryItem, PantryMovement, UsageStat } from '@abodenestly/contract';
import { round3 } from '../lib/quantity.ts';

// PANT-11 / DESIGN D5, computed on the device from the local movements. It mirrors `GET /pantry/usage`
// (api/_lib/usage.ts): consumption is `used` movements with a negative delta over the last 8 weeks, averaged
// over the item's own history, but over at least one week and at most those 8.
const DAY_MS = 86_400_000;
export const BAR_WEEKS = 8;
/** Less movement history than this is not enough to call a rate (D5 `insufficient-data`). */
export const MIN_HISTORY_DAYS = 14;

/** One D5 row: the contract's `UsageStat` plus eight weekly bars, oldest first. */
export type UsageRow = UsageStat & { bars: number[] };
export type UsageModel = { state: 'insufficient-data' | 'populated'; rows: UsageRow[] };

const isConsumption = (m: PantryMovement) => m.reason === 'used' && m.delta < 0;

export function usageModel(items: readonly PantryItem[], movements: readonly PantryMovement[], now: Date): UsageModel {
  const nowMs = now.getTime();
  const live = movements.filter((m) => m.deleted_at == null && Date.parse(m.created_at) <= nowMs);
  if (live.length === 0) return { state: 'insufficient-data', rows: [] };
  const earliest = Math.min(...live.map((m) => Date.parse(m.created_at)));
  if ((nowMs - earliest) / DAY_MS < MIN_HISTORY_DAYS) return { state: 'insufficient-data', rows: [] };

  // Items of the same name (any unit) are one row, like the server's `name_key` grouping.
  const groups = new Map<string, { name: string; unit: string | null; ids: Set<string> }>();
  for (const item of items) {
    if (item.deleted_at != null) continue;
    const g = groups.get(item.name_key) ?? { name: item.name, unit: item.unit, ids: new Set<string>() };
    // Like the server's `min(unit)`: a null unit never hides a real one.
    if (g.unit == null && item.unit != null) g.unit = item.unit;
    g.ids.add(item.id);
    groups.set(item.name_key, g);
  }

  if (groups.size === 0) return { state: 'insufficient-data', rows: [] };

  const windowStart = nowMs - BAR_WEEKS * 7 * DAY_MS;
  const rows: UsageRow[] = [];
  for (const [name_key, g] of groups) {
    const own = live.filter((m) => g.ids.has(m.pantry_item_id));
    const bars = new Array<number>(BAR_WEEKS).fill(0);
    let consumed = 0;
    let first = Infinity;
    let restocked = -Infinity;
    for (const m of own) {
      const at = Date.parse(m.created_at);
      first = Math.min(first, at);
      if (m.delta > 0 && (m.reason === 'added' || m.reason === 'restocked')) restocked = Math.max(restocked, at);
      if (isConsumption(m) && at >= windowStart) {
        consumed += -m.delta;
        const week = Math.min(BAR_WEEKS - 1, Math.floor((at - windowStart) / (7 * DAY_MS)));
        bars[week]! += -m.delta;
      }
    }
    const weeks = Number.isFinite(first) ? Math.min(BAR_WEEKS, Math.max(1, (nowMs - first) / (7 * DAY_MS))) : 1;
    rows.push({
      name_key,
      name: g.name,
      unit: g.unit,
      per_week: Math.round((consumed / weeks) * 100) / 100,
      last_restocked: Number.isFinite(restocked) ? new Date(restocked).toISOString().slice(0, 10) : null,
      bars: bars.map(round3),
    });
  }
  rows.sort((a, b) => b.per_week - a.per_week || a.name_key.localeCompare(b.name_key));
  return { state: 'populated', rows };
}

/** Bar heights as a share of the row's busiest week, so a quiet item is not drawn flat next to a busy one. */
export function barHeights(bars: readonly number[]): number[] {
  const max = Math.max(0, ...bars);
  return bars.map((b) => (max === 0 ? 0 : Math.round((b / max) * 100)));
}

/** "2.5 pcs / week", at most 2 decimals. */
export function perWeekLabel(perWeek: number, unit: string | null): string {
  const n = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 }).format(perWeek);
  return unit ? `${n} ${unit} / week` : `${n} / week`;
}

/** "Last restocked 30 Nov", or "Never restocked". The date is a UTC calendar date, like the server's. */
export function restockedLabel(date: string | null): string {
  if (!date) return 'Never restocked';
  const text = new Intl.DateTimeFormat(undefined, { day: 'numeric', month: 'short', timeZone: 'UTC' }).format(new Date(`${date}T00:00:00Z`));
  return `Last restocked ${text}`;
}
