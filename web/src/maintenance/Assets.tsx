import { useMemo, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { todayISO } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { EmptyState } from '../ui/EmptyState.tsx';
import { ListRow } from '../ui/ListRow.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { AssetFormFields } from './AssetSheet.tsx';
import { QrScanSheet } from './QrScanSheet.tsx';
import { emptyAssetForm, groupByRoom, liveAssets, saveAsset, warrantyCaption, warrantyState, type AssetForm } from './Assets.ts';
import { liveHouses } from './House.ts';
import styles from './Assets.module.css';

// DESIGN E8. Reads only the local database and writes through the outbox, so it all works offline.
export function Assets() {
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const navigate = useNavigate();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [adding, setAdding] = useState(false);
  const [scanning, setScanning] = useState(false);
  const rows = useLiveQuery(async () => (db && householdId ? liveAssets(await db.asset.where('household_id').equals(householdId).toArray()) : null), [db, householdId]);
  const houses = useLiveQuery(async () => (db && householdId ? liveHouses(await db.house.where('household_id').equals(householdId).toArray()) : []), [db, householdId]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || !rows || !db || !householdId) return null;
  const today = todayISO();

  const create = async (form: AssetForm) => {
    const id = await saveAsset(db, deps, { householdId, form });
    setAdding(false);
    // The detail screen is where a manual or photo is attached, so a new asset opens there.
    navigate(`/maintenance/assets/${id}`);
  };

  return (
    <div className={styles.house} data-testid="assets">
      <Link to="/maintenance" className={styles.back}>
        Maintenance
      </Link>
      <div className={styles.head}>
        <h2 className={styles.heading}>Assets</h2>
        <span className={styles.labelActions}>
          <button type="button" className={styles.secondary} onClick={() => setScanning(true)}>
            Scan QR
          </button>
          <button type="button" className={styles.plus} aria-label="New asset" onClick={() => setAdding(true)}>
            +
          </button>
        </span>
      </div>
      {rows.length === 0 ? (
        <EmptyState
          title="No assets yet"
          text="Keep what your house owns in one place, with its warranty, receipts and manuals."
          action={
            <button type="button" className={styles.primary} onClick={() => setAdding(true)}>
              Add an asset
            </button>
          }
        />
      ) : (
        groupByRoom(rows).map((g) => (
          <section key={g.room ?? '__none'} className={styles.group} aria-label={g.room ?? 'No room'}>
            <h3 className={styles.groupHead}>{g.room ?? 'No room'}</h3>
            <ul className={styles.rows}>
              {g.assets.map((a) => (
                <ListRow
                  key={a.id}
                  title={a.name}
                  chip={a.kind ?? undefined}
                  caption={warrantyCaption(a.warranty_until, today) ?? undefined}
                  captionTone={warrantyState(a.warranty_until, today) === 'expired' ? 'danger' : warrantyState(a.warranty_until, today) === 'expiring' ? 'warn' : undefined}
                  onOpen={() => navigate(`/maintenance/assets/${a.id}`)}
                />
              ))}
            </ul>
          </section>
        ))
      )}
      {adding ? (
        <Sheet title="New asset" onClose={() => setAdding(false)}>
          <AssetFormFields id="asset-new" initial={emptyAssetForm} houses={houses ?? []} onSave={create} />
        </Sheet>
      ) : null}
      {scanning ? <QrScanSheet onClose={() => setScanning(false)} /> : null}
    </div>
  );
}
