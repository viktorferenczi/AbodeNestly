import { useCallback, useEffect } from 'react';
import { useAuth } from '../core/auth/AuthProvider.tsx';
import type { HouseholdDb } from '../sync/db.ts';
import { useSync } from '../sync/SyncEngine.ts';
import { drainOrders } from './Reorder.ts';

/** SHOP-07: queued store-order teaches go out when the list opens, when the network returns and after each sync. */
export function useDrainOrders(db: HouseholdDb | null | undefined, householdId: string | undefined): () => void {
  const { client } = useAuth();
  const sync = useSync();
  const drain = useCallback(() => {
    if (db && householdId) void drainOrders(db, client, householdId).catch(() => undefined);
  }, [db, householdId, client]);
  useEffect(() => {
    if (!db || !householdId) return;
    drain();
    window.addEventListener('online', drain);
    const unsubscribe = sync.subscribe(() => {
      if (sync.getPhase() === 'idle') drain();
    });
    return () => {
      window.removeEventListener('online', drain);
      unsubscribe();
    };
  }, [db, householdId, drain, sync]);
  return drain;
}
