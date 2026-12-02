import { useEffect } from 'react';
import { useApi } from '../api/ApiProvider.tsx';
import type { HouseholdDb } from '../../sync/db.ts';
import type { MutateDeps } from '../../sync/outbox.ts';
import { useSync } from '../../sync/SyncEngine.ts';
import { drainLookups } from './Barcode.ts';

/** SHOP-10, PANT-09: queued barcode lookups resolve when the screen opens, when the network returns and after each sync. */
export function useDrainLookups(db: HouseholdDb | null | undefined, householdId: string | undefined, deps: Partial<MutateDeps>): void {
  const api = useApi();
  const sync = useSync();
  useEffect(() => {
    if (!db || !householdId) return;
    const drain = () => void drainLookups(db, deps, api, householdId).catch(() => undefined);
    drain();
    window.addEventListener('online', drain);
    const unsubscribe = sync.subscribe(() => {
      if (sync.getPhase() === 'idle') drain();
    });
    return () => {
      window.removeEventListener('online', drain);
      unsubscribe();
    };
  }, [db, householdId, deps, api, sync]);
}
