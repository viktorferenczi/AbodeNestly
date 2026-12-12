import type { Asset, CostReport, MaintLog } from '@abodenestly/contract';

const cents = (n: number): number => Math.round(n * 100) / 100;

/**
 * DESIGN E15, the device twin of `GET /reports/maintenance-costs` (`api/_lib/costs.ts`): what upkeep cost in one calendar
 * year, from the local logs. Logs with no cost and deleted logs are left out. `by_asset` is one row per asset with cost that
 * year, largest first; logs with no asset are one row with a null id and an empty name. `by_month` always has twelve rows.
 */
export function costReport(logs: MaintLog[], assets: Pick<Asset, 'id' | 'name'>[], year: number, currency: string): CostReport {
  const months = Array.from({ length: 12 }, () => 0);
  const byAsset = new Map<string | null, { asset_id: string | null; asset_name: string; total: number }>();
  for (const l of logs) {
    if (l.deleted_at != null || l.cost == null || Number(l.done_at.slice(0, 4)) !== year) continue;
    const month = Number(l.done_at.slice(5, 7));
    if (!(month >= 1 && month <= 12)) continue;
    months[month - 1] = (months[month - 1] ?? 0) + l.cost;
    const name = l.asset_id ? (assets.find((a) => a.id === l.asset_id)?.name ?? '') : '';
    const entry = byAsset.get(l.asset_id) ?? { asset_id: l.asset_id, asset_name: name, total: 0 };
    entry.total += l.cost;
    byAsset.set(l.asset_id, entry);
  }
  return {
    year,
    total: cents(months.reduce((a, b) => a + b, 0)),
    currency,
    by_asset: [...byAsset.values()].map((a) => ({ ...a, total: cents(a.total) })).sort((a, b) => b.total - a.total || a.asset_name.localeCompare(b.asset_name)),
    by_month: months.map((total, i) => ({ month: i + 1, total: cents(total) })),
  };
}

/** The years the picker offers: every year with a costed log, and the current one, newest first. */
export function costYears(logs: MaintLog[], today: string): number[] {
  const years = new Set<number>([Number(today.slice(0, 4))]);
  for (const l of logs) if (l.deleted_at == null && l.cost != null) years.add(Number(l.done_at.slice(0, 4)));
  return [...years].filter(Number.isFinite).sort((a, b) => b - a);
}

/** A bar's width as a share of the largest value, 0 to 100. */
export const barShare = (value: number, max: number): number => (max <= 0 ? 0 : Math.round((value / max) * 100));
