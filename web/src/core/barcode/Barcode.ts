import type { Product } from '@abodenestly/contract';
import { nameKey } from '../../lib/nameKey.ts';
import type { ApiClient } from '../api/apiClient.ts';
import type { HouseholdDb } from '../../sync/db.ts';
import { mutate, type MutateDeps } from '../../sync/outbox.ts';

// SHOP-10: barcode scan to add. Pure logic; the camera and the screen live in BarcodeScanner.tsx.

const CODE_RE = /^\d{8,14}$/;
export const CODE_ERROR = 'Enter 8 to 14 digits';
export const NAMES_KEY = 'abodenestly.barcodeNames';
export const LOOKUPS_KEY = 'abodenestly.barcodeLookups';
export const NAMES_CAP = 200;

/** Same rule as the API (api/_lib/products.ts): 8 to 14 digits, no check-digit test. */
export const isValidCode = (code: string): boolean => CODE_RE.test(code);

function readJson<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    return raw ? (JSON.parse(raw) as T) : fallback;
  } catch {
    return fallback;
  }
}
function writeJson(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Storage full or blocked: the cache and queue are conveniences, the list item itself is already stored.
  }
}

// ---------- names typed for codes the API does not know (DESIGN C7 not-found) ----------

type NameEntry = { code: string; name: string };

// An array, not an object: 8-digit codes are integer-like keys, which an object orders numerically, not by insertion.
// The old object format fails the array check and is ignored.
function readNames(): NameEntry[] {
  const raw = readJson<unknown>(NAMES_KEY, []);
  return Array.isArray(raw) ? (raw as NameEntry[]).filter((e) => typeof e?.code === 'string' && typeof e?.name === 'string') : [];
}

export const cachedName = (code: string): string | null => readNames().find((e) => e.code === code)?.name ?? null;

/** Remembers `code → name` on this device; the oldest entries beyond NAMES_CAP are dropped. */
export function cacheName(code: string, name: string): void {
  const list = readNames().filter((e) => e.code !== code);
  list.push({ code, name });
  writeJson(NAMES_KEY, list.slice(-NAMES_CAP));
}

// ---------- adding ----------

/**
 * What a module supplies to the scanner (SPEC §2 principle 2: the scanner knows no module): stores one new row with
 * this name, and with `barcode` only for a product the lookup found (the foreign key needs its row), and returns its id.
 */
export type AddRow = (row: { name: string; barcode?: string }) => Promise<string>;

/** The table a scanned row lives in, so a queued lookup can fix it up later. */
export type ScanTable = 'list_item' | 'pantry_item';

/** A found product: its name and barcode (the product row exists now, so the foreign key holds). */
export const addProduct = (add: AddRow, product: Product): Promise<string> => add({ name: product.name, barcode: product.barcode });

/** Not found: the typed name, with no barcode column (product(barcode) has no row), remembered for next time. */
export async function addNamed(add: AddRow, code: string, name: string): Promise<string> {
  const id = await add({ name: name.trim() });
  cacheName(code, name.trim());
  return id;
}

export type PendingLookup = { householdId: string; itemId: string; code: string; table?: 'pantry_item' };

export const pendingLookups = (): PendingLookup[] => readJson<PendingLookup[]>(LOOKUPS_KEY, []);
const savePending = (list: PendingLookup[]) => writeJson(LOOKUPS_KEY, list);

/** Offline: the code becomes the name, no barcode, and the lookup is queued for later. */
export async function addOffline(add: AddRow, table: ScanTable, householdId: string, code: string): Promise<string> {
  const id = await add({ name: code });
  const entry: PendingLookup = { householdId, itemId: id, code };
  if (table === 'pantry_item') entry.table = 'pantry_item';
  savePending([...pendingLookups(), entry]);
  return id;
}

// ---------- lookup ----------

export type LookupResult = { kind: 'found'; product: Product } | { kind: 'not-found' } | { kind: 'offline' } | { kind: 'error' };

/** Only a missing network or a 502 can pass by itself, so only those count as offline; 401 or 500 are `error`. */
export const isTransient = (code: string): boolean => code === 'network' || code === 'retryable';

export async function lookup(api: ApiClient, code: string, online: boolean): Promise<LookupResult> {
  if (!online) return { kind: 'offline' };
  const res = await api.getProduct(code);
  if (res.ok) return { kind: 'found', product: res.value };
  if (res.error.code === 'not_found') return { kind: 'not-found' };
  return isTransient(res.error.code) ? { kind: 'offline' } : { kind: 'error' };
}

// ---------- queued lookups ----------

type DrainRequest = { db: HouseholdDb; deps: Partial<MutateDeps>; api: ApiClient; householdId: string };

let running = false;
let latest: DrainRequest | null = null;

/**
 * Resolves the household's queued lookups. A product renames the item and sets its barcode, but only while the item
 * still exists and is still named after the code, so a rename by the person wins. A 404 drops the entry; a network
 * or 502 failure keeps it for the next drain; any other failure drops it. Entries of other households wait until that household is open.
 * A call during a pass is remembered (the latest one wins) and runs as one more pass when the current one ends, even
 * if it threw (a household switch closes the database). For the same household that pass skips the entries that just
 * failed transiently, so they are not fetched twice back to back.
 */
export async function drainLookups(db: HouseholdDb, deps: Partial<MutateDeps>, api: ApiClient, householdId: string): Promise<void> {
  const request: DrainRequest = { db, deps, api, householdId };
  if (running) {
    latest = request;
    return;
  }
  running = true;
  let failed: unknown;
  try {
    let current: DrainRequest | null = request;
    let skip = new Set<string>();
    while (current) {
      latest = null;
      let failedNow = new Set<string>();
      try {
        failedNow = await drainPass(current, skip);
      } catch (e) {
        if (current === request) failed = e;
      }
      const next = latest as DrainRequest | null; // a call during the pass may have set it
      skip = next && next.householdId === current.householdId ? failedNow : new Set();
      current = next;
    }
  } finally {
    running = false;
    latest = null;
  }
  if (failed !== undefined) throw failed;
}

/** One pass over the queue; returns the item ids that failed transiently. */
async function drainPass({ db, deps, api, householdId }: DrainRequest, skip: Set<string>): Promise<Set<string>> {
  const failedNow = new Set<string>();
  if (!navigator.onLine) return failedNow;
  const mine = pendingLookups().filter((e) => e.householdId === householdId && !skip.has(e.itemId));
  for (const entry of mine) {
    const res = await api.getProduct(entry.code);
    // Keep the entry only for failures that can pass; anything else would be retried forever.
    if (!res.ok && isTransient(res.error.code)) {
      failedNow.add(entry.itemId);
      continue;
    }
    if (res.ok) {
      const table = entry.table ?? 'list_item';
      const row = await db.table(table).get(entry.itemId);
      if (row && row.deleted_at == null && row.name === entry.code) {
        await mutate(db, deps).patch(table, row.id, { name: res.value.name, barcode: res.value.barcode }, { name_key: nameKey(res.value.name) });
      }
    }
    // Re-read: the queue may have grown while the lookup was in flight.
    savePending(pendingLookups().filter((e) => !(e.householdId === entry.householdId && e.itemId === entry.itemId)));
  }
  return failedNow;
}
