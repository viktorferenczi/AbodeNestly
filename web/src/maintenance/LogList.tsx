import { useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { readMembersCache } from '../core/membersCache.ts';
import { formatDay } from '../lib/dates.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { liveAssets } from './Assets.ts';
import { ExportPdfButton } from './ExportPdfButton.tsx';
import { yearRange } from './ExportPdf.ts';
import { filterLogs, liveLogs, logYears, money, whoName } from './Log.ts';
import styles from './Tasks.module.css';

// DESIGN E6: date, task, asset, cost and who for each entry, newest first, filtered by asset and year. Local reads only, so it works offline. Export is MAINT-13.
export function LogList() {
  const { status, db, household, modules } = useHousehold();
  const { session } = useAuth();
  const navigate = useNavigate();
  const householdId = household?.id;
  const [filter, setFilter] = useState({ assetId: '', year: '' });
  const data = useLiveQuery(async () => {
    if (!db || !householdId) return null;
    const [logs, tasks, assets] = await Promise.all([
      db.maint_log.where('household_id').equals(householdId).toArray(),
      db.maint_task.where('household_id').equals(householdId).toArray(),
      db.asset.where('household_id').equals(householdId).toArray(),
    ]);
    return { logs: liveLogs(logs), tasks, assets: liveAssets(assets) };
  }, [db, householdId]);
  const members = useMemo(() => (householdId ? (readMembersCache(householdId) ?? []) : []), [householdId]);

  if (status !== 'ready' || !modules.maintenance || !data || !householdId) return null;
  const me = session?.user.id ?? null;
  const currency = household?.currency ?? 'EUR';
  const shown = filterLogs(data.logs, filter);
  const years = logYears(data.logs);

  return (
    <div className={styles.house} data-testid="log-list">
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Log</h2>
        {data.logs.length > 0 ? <ExportPdfButton range={yearRange(filter.year ? Number(filter.year) : null)} /> : null}
      </div>
      {data.logs.length === 0 ? (
        <EmptyState title="No entries yet" text="When you mark a task done, it is written down here." />
      ) : (
        <>
          <div className={styles.filters}>
            <label className={styles.field}>
              Asset
              <select value={filter.assetId} onChange={(e) => setFilter((f) => ({ ...f, assetId: e.target.value }))}>
                <option value="">All assets</option>
                {data.assets.map((a) => (
                  <option key={a.id} value={a.id}>
                    {a.name}
                  </option>
                ))}
              </select>
            </label>
            <label className={styles.field}>
              Year
              <select value={filter.year} onChange={(e) => setFilter((f) => ({ ...f, year: e.target.value }))}>
                <option value="">All years</option>
                {years.map((y) => (
                  <option key={y} value={y}>
                    {y}
                  </option>
                ))}
              </select>
            </label>
          </div>
          {shown.length === 0 ? (
            <p>Nothing matches this filter.</p>
          ) : (
            <ul className={styles.rows} aria-label="Log entries">
              {shown.map((l) => {
                const task = data.tasks.find((t) => t.id === l.task_id);
                const asset = data.assets.find((a) => a.id === l.asset_id);
                const who = whoName(l.done_by, me, members);
                return (
                  <ListRow
                    key={l.id}
                    title={task?.title ?? 'Task'}
                    chip={asset?.name}
                    subtitle={[formatDay(l.done_at), who].filter(Boolean).join(' · ')}
                    trailing={l.cost == null ? undefined : money(l.cost, currency)}
                    onOpen={() => void navigate(`/maintenance/log/${l.id}`)}
                  />
                );
              })}
            </ul>
          )}
        </>
      )}
    </div>
  );
}
