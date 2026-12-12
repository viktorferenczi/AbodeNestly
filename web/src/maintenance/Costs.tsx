import { useState } from 'react';
import { Link } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { todayISO } from '../lib/dates.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { barShare, costReport, costYears } from './Costs.ts';
import { ExportPdfButton } from './ExportPdfButton.tsx';
import { yearRange } from './ExportPdf.ts';
import { money } from './Log.ts';
import styles from './Tasks.module.css';

const monthName = (m: number) => new Intl.DateTimeFormat(undefined, { month: 'short', timeZone: 'UTC' }).format(new Date(Date.UTC(2000, m - 1, 1)));

// DESIGN E15: the year's total, the cost per asset and per month, from the local logs, so it works offline.
export function Costs() {
  const { status, db, household, modules } = useHousehold();
  const householdId = household?.id;
  const [picked, setPicked] = useState<number | null>(null);
  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [logs, assets] = await Promise.all([db.maint_log.where('household_id').equals(householdId).toArray(), db.asset.where('household_id').equals(householdId).toArray()]);
    return { logs, assets };
  }, [db, householdId]);

  if (status !== 'ready' || !modules.maintenance || !data || !householdId) return null;
  const today = todayISO();
  const currency = household?.currency ?? 'EUR';
  const years = costYears(data.logs, today);
  const year = picked ?? years[0] ?? Number(today.slice(0, 4));
  const report = costReport(data.logs, data.assets, year, currency);
  const hasData = report.by_asset.length > 0;
  const maxMonth = Math.max(...report.by_month.map((m) => m.total));
  const maxAsset = Math.max(0, ...report.by_asset.map((a) => a.total));

  return (
    <div className={styles.house} data-testid="costs" data-state={hasData ? 'populated' : 'no-data'}>
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Reports</h2>
        <label className={styles.field}>
          Year
          <select value={year} onChange={(e) => setPicked(Number(e.target.value))}>
            {years.includes(year) ? null : <option value={year}>{year}</option>}
            {years.map((y) => (
              <option key={y} value={y}>
                {y}
              </option>
            ))}
          </select>
        </label>
      </div>
      {!hasData ? (
        <EmptyState title="No costs in this year" text="Costs you enter when you mark a task done show up here." />
      ) : (
        <>
          <p data-testid="costs-total">
            <strong>Total {report.year}: </strong>
            {money(report.total, currency)}
          </p>
          <ExportPdfButton range={yearRange(year)} />
          <section className={styles.section} aria-label="By asset">
            <h3 className={styles.sectionHead}>By asset</h3>
            <ul className={styles.bars}>
              {report.by_asset.map((a) => (
                <li key={a.asset_id ?? 'none'} className={styles.barRow} data-testid="cost-asset">
                  <span className={styles.barLabel}>{a.asset_name || 'No asset'}</span>
                  <span className={styles.barTrack} aria-hidden="true">
                    <span className={styles.barFill} style={{ width: `${barShare(a.total, maxAsset)}%` }} />
                  </span>
                  <span>{money(a.total, currency)}</span>
                </li>
              ))}
            </ul>
          </section>
          <section className={styles.section} aria-label="By month">
            <h3 className={styles.sectionHead}>By month</h3>
            <ul className={styles.bars}>
              {report.by_month.map((m) => (
                <li key={m.month} className={styles.barRow} data-testid="cost-month">
                  <span className={styles.barLabel}>{monthName(m.month)}</span>
                  <span className={styles.barTrack} aria-hidden="true">
                    <span className={styles.barFill} style={{ width: `${barShare(m.total, maxMonth)}%` }} />
                  </span>
                  <span>{money(m.total, currency)}</span>
                </li>
              ))}
            </ul>
          </section>
        </>
      )}
    </div>
  );
}
