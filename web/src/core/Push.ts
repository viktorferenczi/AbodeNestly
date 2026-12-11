import type { ApiClient } from './api/apiClient.ts';

export type PushPermission = NotificationPermission | 'unsupported';
export type PushOutcome = 'registered' | 'unsupported' | 'not-granted' | 'failed';

/** The browser parts of web push, so a test can pass a fake (TESTING §7). */
export type PushDeps = {
  api: Pick<ApiClient, 'registerDevice'>;
  /** The VAPID public key (`VITE_VAPID_PUBLIC_KEY`); no key, no web push. */
  vapidKey: string | undefined;
  permission: () => PushPermission;
  requestPermission: () => Promise<PushPermission>;
  /** Registers `/sw.js`, subscribes (or reuses the subscription) and returns its JSON, or null when it cannot. */
  subscribe: (vapidKey: string) => Promise<string | null>;
};

const urlBase64ToBytes = (value: string): Uint8Array<ArrayBuffer> => {
  const padded = value.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(value.length / 4) * 4, '=');
  const raw = atob(padded);
  const bytes = new Uint8Array(new ArrayBuffer(raw.length));
  for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
  return bytes;
};

const supported = (): boolean =>
  typeof window !== 'undefined' && 'Notification' in window && 'serviceWorker' in navigator && 'PushManager' in window;

export function browserPushDeps(api: Pick<ApiClient, 'registerDevice'>): PushDeps {
  return {
    api,
    vapidKey: import.meta.env.VITE_VAPID_PUBLIC_KEY || undefined,
    permission: () => (supported() ? Notification.permission : 'unsupported'),
    requestPermission: async () => (supported() ? Notification.requestPermission() : 'unsupported'),
    subscribe: async (vapidKey) => {
      const registration = await navigator.serviceWorker.register('/sw.js');
      await navigator.serviceWorker.ready;
      const subscription =
        (await registration.pushManager.getSubscription()) ??
        (await registration.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: urlBase64ToBytes(vapidKey) }));
      return JSON.stringify(subscription.toJSON());
    },
  };
}

/**
 * PANT-16 AC1: with notification permission granted, subscribes this browser and sends the token to `POST /devices`.
 * Safe to call on every start: the server upserts the token, so a repeat only refreshes `last_seen`.
 */
export async function registerPush(deps: PushDeps): Promise<PushOutcome> {
  if (deps.permission() === 'unsupported' || !deps.vapidKey) return 'unsupported';
  if (deps.permission() !== 'granted') return 'not-granted';
  try {
    const token = await deps.subscribe(deps.vapidKey);
    if (!token) return 'failed';
    const result = await deps.api.registerDevice({ platform: 'web', token });
    return result.ok ? 'registered' : 'failed';
  } catch {
    return 'failed';
  }
}

/** The "Turn on notifications" tap: asks once, then registers when it was allowed. */
export async function enablePush(deps: PushDeps): Promise<PushOutcome> {
  if (deps.permission() === 'default') await deps.requestPermission();
  return registerPush(deps);
}
