import { useEffect, useMemo } from 'react';
import { useApi } from './api/ApiProvider.tsx';
import { browserPushDeps, registerPush, type PushDeps } from './Push.ts';

// Mounted once in the signed-in shell: registers this browser for push when the user already allowed it (PANT-16 AC1).
export function PushRegistration({ deps }: { deps?: PushDeps }) {
  const api = useApi();
  const resolved = useMemo(() => deps ?? browserPushDeps(api), [deps, api]);
  useEffect(() => {
    void registerPush(resolved);
  }, [resolved]);
  return null;
}
