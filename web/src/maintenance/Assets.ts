import type { Asset } from '@abodenestly/contract';
import { daysBetween, formatDay, isISODate } from '../lib/dates.ts';
import type { HouseholdDb } from '../sync/db.ts';
import { mutate, type MutateDeps } from '../sync/outbox.ts';

/** What the sheet edits, as typed. Dates are `YYYY-MM-DD` or empty; the price is a decimal string or empty. */
export type AssetForm = {
  name: string;
  kind: string;
  brand: string;
  model: string;
  serial: string;
  room: string;
  houseId: string;
  purchaseDate: string;
  purchasePrice: string;
  warrantyUntil: string;
  notes: string;
};

export const emptyAssetForm: AssetForm = {
  name: '',
  kind: '',
  brand: '',
  model: '',
  serial: '',
  room: '',
  houseId: '',
  purchaseDate: '',
  purchasePrice: '',
  warrantyUntil: '',
  notes: '',
};

export const assetFormOf = (a: Asset): AssetForm => ({
  name: a.name,
  kind: a.kind ?? '',
  brand: a.brand ?? '',
  model: a.model ?? '',
  serial: a.serial ?? '',
  room: a.room ?? '',
  houseId: a.house_id ?? '',
  purchaseDate: a.purchase_date ?? '',
  purchasePrice: a.purchase_price == null ? '' : String(a.purchase_price),
  warrantyUntil: a.warranty_until ?? '',
  notes: a.notes ?? '',
});

/** The warranty caption turns to the warn colour this many days before the end. */
export const WARRANTY_SOON_DAYS = 30;

const byName = (a: Asset, b: Asset) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }) || a.id.localeCompare(b.id);

export const liveAssets = (rows: Asset[]): Asset[] => rows.filter((a) => a.deleted_at == null).sort(byName);

export type AssetGroup = { room: string | null; assets: Asset[] };

/** DESIGN E8: grouped by room, rooms in name order, assets with no room last. */
export function groupByRoom(assets: Asset[]): AssetGroup[] {
  const rooms = new Map<string, Asset[]>();
  const none: Asset[] = [];
  for (const a of assets) {
    const room = a.room?.trim();
    if (!room) none.push(a);
    else {
      const key = room.toLocaleLowerCase();
      rooms.set(key, [...(rooms.get(key) ?? []), a]);
    }
  }
  const groups: AssetGroup[] = [...rooms.values()]
    .map((list) => ({ room: list[0]!.room!.trim(), assets: list }))
    .sort((a, b) => a.room.localeCompare(b.room, undefined, { sensitivity: 'base' }));
  if (none.length > 0) groups.push({ room: null, assets: none });
  return groups;
}

/** `expiring`: today up to 30 days ahead; `expired`: before today. */
export function warrantyState(warrantyUntil: string | null, today: string): 'expired' | 'expiring' | null {
  if (!warrantyUntil) return null;
  const days = daysBetween(today, warrantyUntil);
  if (days < 0) return 'expired';
  return days <= WARRANTY_SOON_DAYS ? 'expiring' : null;
}

/** "Warranty until 3 Dec 2026", "Warranty ends 3 Dec 2026 · soon" or "Warranty ended 1 Dec 2026"; null with no date. Colour never carries it alone. */
export function warrantyCaption(warrantyUntil: string | null, today: string, locale?: string): string | null {
  if (!warrantyUntil) return null;
  const day = formatDay(warrantyUntil, locale);
  const state = warrantyState(warrantyUntil, today);
  if (state === 'expired') return `Warranty ended ${day}`;
  return state === 'expiring' ? `Warranty ends ${day} · soon` : `Warranty until ${day}`;
}

export type AssetProblems = { name?: 'empty'; purchaseDate?: 'date'; warrantyUntil?: 'date'; purchasePrice?: 'price' };

/** SPEC §8 / MAINT-02-db: the name is required. The rest only has to be well formed when given. */
export function validateAsset(f: AssetForm): AssetProblems {
  const out: AssetProblems = {};
  if (!f.name.trim()) out.name = 'empty';
  if (f.purchaseDate.trim() && !isISODate(f.purchaseDate.trim())) out.purchaseDate = 'date';
  if (f.warrantyUntil.trim() && !isISODate(f.warrantyUntil.trim())) out.warrantyUntil = 'date';
  if (f.purchasePrice.trim() && !/^\d+([.,]\d{1,2})?$/.test(f.purchasePrice.trim())) out.purchasePrice = 'price';
  return out;
}

const orNull = (s: string) => (s.trim() === '' ? null : s.trim());

const fieldsOf = (f: AssetForm) => ({
  house_id: orNull(f.houseId),
  name: f.name.trim(),
  kind: orNull(f.kind),
  brand: orNull(f.brand),
  model: orNull(f.model),
  serial: orNull(f.serial),
  room: orNull(f.room),
  purchase_date: orNull(f.purchaseDate),
  purchase_price: f.purchasePrice.trim() ? Number(f.purchasePrice.trim().replace(',', '.')) : null,
  warranty_until: orNull(f.warrantyUntil),
  notes: orNull(f.notes),
});

/** The server owns updated_at, sync_seq and qr_code; the local row carries placeholders until the next pull replaces it. */
export async function saveAsset(
  db: HouseholdDb,
  deps: Partial<MutateDeps>,
  input: { householdId: string; id?: string; form: AssetForm },
): Promise<string> {
  const fields = fieldsOf(input.form);
  if (input.id) {
    await mutate(db, deps).patch('asset', input.id, fields);
    return input.id;
  }
  const id = (deps.uuid ?? (() => crypto.randomUUID()))();
  const now = (deps.now ?? (() => new Date().toISOString()))();
  const row: Asset = { id, household_id: input.householdId, ...fields, qr_code: null, deleted_at: null, created_at: now, updated_at: now, sync_seq: 0 };
  await mutate(db, deps).upsert('asset', row);
  return id;
}
