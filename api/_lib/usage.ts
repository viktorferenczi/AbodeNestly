import type { UsageStat } from '@abodenestly/contract';
import type { Queryable } from './queryable.ts';
import { ApiError } from './errors.ts';

// PANT-11 (SPEC §4, §7): per-item average weekly consumption, from movements.
// Consumption is stock taken out by use: movements with reason `used` and a negative delta.
// Only the last 8 weeks (the sparkline of DESIGN D5) are counted. They are averaged over the item's own history,
// but over at least one week (a single burst is not multiplied up) and at most those 8 weeks.
export const WINDOW_DAYS = 56;
const DAY_MS = 86_400_000;

type UsageRow = {
  name_key: string;
  name: string;
  unit: string | null;
  consumed: string | number | null;
  first_at: Date | string | null;
  last_restocked: Date | string | null;
};

const isoDate = (v: Date | string): string => (v instanceof Date ? v : new Date(v)).toISOString().slice(0, 10);

// Pure, so a fixed fixture and a fixed `now` give a fixed answer.
export function toUsageStats(rows: UsageRow[], now: Date): UsageStat[] {
  return rows
    .map((r): UsageStat => {
      const consumed = Number(r.consumed ?? 0);
      let perWeek = 0;
      if (consumed > 0 && r.first_at !== null) {
        const days = (now.getTime() - new Date(r.first_at).getTime()) / DAY_MS;
        perWeek = consumed / Math.min(WINDOW_DAYS / 7, Math.max(1, days / 7));
      }
      return {
        name_key: r.name_key,
        name: r.name,
        unit: r.unit,
        per_week: Math.round(perWeek * 100) / 100,
        last_restocked: r.last_restocked === null ? null : isoDate(r.last_restocked),
      };
    })
    .sort((a, b) => b.per_week - a.per_week || a.name_key.localeCompare(b.name_key));
}

// Runs inside withUser, so RLS limits every row to households the caller belongs to.
export async function loadUsage(client: Queryable, householdId: string, now: Date = new Date()): Promise<UsageStat[]> {
  // RLS hides a household the caller does not belong to, so no row means "not yours" (or gone): 403, never an empty list.
  const flag = await client.query('select module_pantry as enabled from household where id = $1 and deleted_at is null', [
    householdId,
  ]);
  if (!flag.rows[0]) throw new ApiError(403, 'forbidden', 'Not a member of this household');
  if (!flag.rows[0].enabled) throw new ApiError(403, 'module_disabled', 'The pantry module is off');

  const since = new Date(now.getTime() - WINDOW_DAYS * DAY_MS);
  const { rows } = await client.query(
    `select i.name_key,
            min(i.name) as name,
            min(i.unit) as unit,
            coalesce(sum(-m.delta) filter (where m.reason = 'used' and m.delta < 0 and m.created_at >= $2), 0) as consumed,
            min(m.created_at) as first_at,
            max(m.created_at) filter (where m.reason in ('added', 'restocked') and m.delta > 0) as last_restocked
       from pantry_item i
       left join pantry_movement m
         on m.pantry_item_id = i.id and m.household_id = i.household_id and m.deleted_at is null
      where i.household_id = $1 and i.deleted_at is null
      group by i.name_key`,
    [householdId, since.toISOString()],
  );
  return toUsageStats(rows as UsageRow[], now);
}
