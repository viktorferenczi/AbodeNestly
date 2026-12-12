import { useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { AttachmentPicker } from '../core/AttachmentPicker.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { formatDay, todayISO } from '../lib/dates.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { Sheet } from '../ui/Sheet.tsx';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { AssetFormFields } from './AssetSheet.tsx';
import { QrLabelSheet } from './QrLabelSheet.tsx';
import { assetFormOf, saveAsset, warrantyCaption, warrantyState, type AssetForm } from './Assets.ts';
import { liveHouses } from './House.ts';
import styles from './Assets.module.css';

const money = (value: number, currency: string) => {
  try {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency }).format(value);
  } catch {
    return String(value);
  }
};

// DESIGN E9. The QR label opens E10 (MAINT-14). Cost totals (MAINT-10) and log entries (MAINT-06) are other stories.
export function AssetDetail() {
  const { id = '' } = useParams();
  const { status, db, household, modules } = useHousehold();
  const sync = useSync();
  const householdId = household?.id;
  const syncRef = useRef(sync);
  syncRef.current = sync;
  const [editing, setEditing] = useState(false);
  const [copied, setCopied] = useState(false);
  const [labelOpen, setLabelOpen] = useState(false);
  const asset = useLiveQuery(async () => (db ? ((await db.asset.get(id)) ?? null) : undefined), [db, id]);
  const houses = useLiveQuery(async () => (db && householdId ? liveHouses(await db.house.where('household_id').equals(householdId).toArray()) : []), [db, householdId]);
  const tasks = useLiveQuery(async () => (db ? (await db.maint_task.filter((t) => t.asset_id === id && t.deleted_at == null).toArray()) : []), [db, id]);
  const deps = useMemo(() => ({ onQueued: () => void syncRef.current.kick() }), []);

  if (status !== 'ready' || !modules.maintenance || asset === undefined || !db || !householdId) return null;
  const back = (
    <Link to="/maintenance/assets" className={styles.back}>
      Assets
    </Link>
  );
  if (asset === null || asset.deleted_at != null) {
    return (
      <div className={styles.house}>
        {back}
        <p>This asset is not here any more.</p>
      </div>
    );
  }

  const today = todayISO();
  const state = warrantyState(asset.warranty_until, today);
  const caption = warrantyCaption(asset.warranty_until, today);
  const house = (houses ?? []).find((h) => h.id === asset.house_id);
  const save = async (form: AssetForm) => {
    await saveAsset(db, deps, { householdId, id: asset.id, form });
    setEditing(false);
  };
  const fact = (label: string, value: string | null | undefined) =>
    value ? (
      <p className={styles.fact}>
        <span>{label}</span>
        <span>{value}</span>
      </p>
    ) : null;

  return (
    <div className={styles.house} data-testid="asset-detail">
      {back}
      <div className={styles.head}>
        <h2 className={styles.heading}>{asset.name}</h2>
        <span className={styles.labelActions}>
          <button type="button" className={styles.secondary} onClick={() => setLabelOpen(true)}>
            QR label
          </button>
          <button type="button" className={styles.secondary} onClick={() => setEditing(true)}>
            Edit
          </button>
        </span>
      </div>
      <div className={styles.facts}>
        {fact('Kind', asset.kind)}
        {fact('Brand', asset.brand)}
        {fact('Model', asset.model)}
        {asset.serial ? (
          <p className={styles.fact}>
            <span>Serial number</span>
            <span>
              {asset.serial}{' '}
              <button
                type="button"
                className={styles.secondary}
                onClick={() => {
                  void navigator.clipboard?.writeText(asset.serial ?? '').then(() => setCopied(true), () => {});
                }}
              >
                {copied ? 'Copied' : 'Copy'}
              </button>
            </span>
          </p>
        ) : null}
        {fact('Room', asset.room)}
        {fact('House', house?.name)}
        {fact('Purchased', asset.purchase_date ? formatDay(asset.purchase_date) : null)}
        {fact('Price', asset.purchase_price == null ? null : money(asset.purchase_price, household?.currency ?? 'EUR'))}
        {caption ? <p className={state === 'expired' ? styles.danger : state === 'expiring' ? styles.warn : undefined}>{caption}</p> : null}
        {fact('Notes', asset.notes)}
      </div>
      <section className={styles.section} aria-label="Files">
        <h3 className={styles.sectionHead}>Photos and manuals</h3>
        <AttachmentPicker householdId={householdId} entity="asset" entityId={asset.id} enabled={modules.maintenance} removable />
      </section>
      <section className={styles.section} aria-label="Tasks">
        <h3 className={styles.sectionHead}>Tasks</h3>
        {(tasks ?? []).length === 0 ? (
          <p>No tasks for this asset yet.</p>
        ) : (
          <ul className={styles.rows}>
            {(tasks ?? []).map((t) => (
              <li key={t.id}>
                <Link to={`/maintenance/tasks/${t.id}`}>{t.title}</Link>
              </li>
            ))}
          </ul>
        )}
      </section>
      {labelOpen ? <QrLabelSheet asset={asset} onClose={() => setLabelOpen(false)} /> : null}
      {editing ? (
        <Sheet title="Edit asset" onClose={() => setEditing(false)}>
          <AssetFormFields key={asset.id} id="asset-edit" initial={assetFormOf(asset)} houses={houses ?? []} onSave={save} />
        </Sheet>
      ) : null}
    </div>
  );
}
