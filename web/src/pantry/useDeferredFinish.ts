import { useCallback, useEffect, useRef, useState } from 'react';
import type { HouseholdDb } from '../sync/db.ts';
import type { MutateDeps } from '../sync/outbox.ts';
import { finishItem, UNDO_MS } from './Items.ts';

export type Finish = { id: string; name: string; reason: 'used' | 'discarded' };

/**
 * DESIGN A6 undo for D1 delete and D3 Used/Discard: `defer` hides the row at once and writes it (`finishItem`) when the
 * undo window ends. Leaving the screen or the page writes what is still waiting; `undo` writes nothing.
 */
export function useDeferredFinish(db: HouseholdDb | null | undefined, deps: Partial<MutateDeps>) {
  const [pending, setPending] = useState<Finish[]>([]);
  const timers = useRef(new Map<string, { entry: Finish; timer: ReturnType<typeof setTimeout> }>());

  useEffect(() => {
    if (!db) return;
    const pendingTimers = timers.current;
    const flush = () => {
      for (const { entry, timer } of pendingTimers.values()) {
        clearTimeout(timer);
        void finishItem(db, deps, entry.id, entry.reason).catch(() => undefined);
      }
      pendingTimers.clear();
      setPending([]);
    };
    window.addEventListener('pagehide', flush);
    return () => {
      window.removeEventListener('pagehide', flush);
      flush();
    };
  }, [db, deps]);

  const defer = useCallback(
    (entry: Finish) => {
      if (!db) return;
      const old = timers.current.get(entry.id);
      if (old) clearTimeout(old.timer);
      const timer = setTimeout(() => {
        timers.current.delete(entry.id);
        setPending((p) => p.filter((x) => x.id !== entry.id));
        void finishItem(db, deps, entry.id, entry.reason).catch(() => undefined);
      }, UNDO_MS);
      timers.current.set(entry.id, { entry, timer });
      setPending((p) => [entry, ...p.filter((x) => x.id !== entry.id)]);
    },
    [db, deps],
  );

  const undo = useCallback((id: string) => {
    const t = timers.current.get(id);
    if (t) clearTimeout(t.timer);
    timers.current.delete(id);
    setPending((p) => p.filter((x) => x.id !== id));
  }, []);

  return { pending, defer, undo };
}
