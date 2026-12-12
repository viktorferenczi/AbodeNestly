import type { CostReport } from '@abodenestly/contract';
import type { Queryable } from './queryable.ts';
import { ApiError } from './errors.ts';

type CostRow = { asset_id: string | null; asset_name: string | null; month: string | number; total: string | number };

const money = (n: number): number => Math.round(n * 100) / 100;

// Pure: one row per asset and month in, the report out. Sums are done on cents-rounded values so 0.1 + 0.2 reads 0.3.
export function toCostReport(rows: CostRow[], year: number, currency: string): CostReport {
  const months = Array.from({ length: 12 }, () => 0);
  const assets = new Map<string | null, { asset_id: string | null; asset_name: string; total: number }>();
  for (const r of rows) {
    const amount = Number(r.total);
    const month = Number(r.month);
    months[month - 1] = (months[month - 1] ?? 0) + amount;
    const entry = assets.get(r.asset_id) ?? { asset_id: r.asset_id, asset_name: r.asset_name ?? '', total: 0 };
    entry.total += amount;
    assets.set(r.asset_id, entry);
  }
  const by_asset = [...assets.values()]
    .map((a) => ({ ...a, total: money(a.total) }))
    .sort((a, b) => b.total - a.total || a.asset_name.localeCompare(b.asset_name));
  return {
    year,
    total: money(months.reduce((a, b) => a + b, 0)),
    currency,
    by_asset,
    by_month: months.map((total, i) => ({ month: i + 1, total: money(total) })),
  };
}

// MAINT-10 (SPEC §4, §7): the cost of upkeep in one calendar year from the household's logs. Logs without a cost and
// soft-deleted logs are left out. `assetId` limits it to one asset. Runs inside withUser, so RLS limits every row to
// households the caller belongs to: no household row means "not yours" (or gone), 403.
export async function loadCostReport(
  client: Queryable,
  householdId: string,
  year: number,
  assetId: string | null,
): Promise<CostReport> {
  const household = await client.query(
    'select currency, module_maintenance as enabled from household where id = $1 and deleted_at is null',
    [householdId],
  );
  const h = household.rows[0] as { currency: string; enabled: boolean } | undefined;
  if (!h) throw new ApiError(403, 'forbidden', 'Not a member of this household');
  if (!h.enabled) throw new ApiError(403, 'module_disabled', 'The maintenance module is off');

  const { rows } = await client.query(
    `select l.asset_id, min(a.name) as asset_name, extract(month from l.done_at)::int as month, sum(l.cost) as total
       from maint_log l left join asset a on a.id = l.asset_id
      where l.household_id = $1 and l.deleted_at is null and l.cost is not null
        and l.done_at >= make_date($2::int, 1, 1) and l.done_at < make_date($2::int + 1, 1, 1)
        and ($3::uuid is null or l.asset_id = $3::uuid)
      group by l.asset_id, extract(month from l.done_at)`,
    [householdId, year, assetId],
  );
  return toCostReport(rows as CostRow[], year, h.currency);
}
