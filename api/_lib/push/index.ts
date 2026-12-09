import { createApns } from './apns.ts';
import { createFcm, type FcmServiceAccount } from './fcm.ts';
import type { Providers } from './types.ts';
import { createWebPush } from './webpush.ts';

export type { Providers, PushMessage, PushProvider, PushResult } from './types.ts';

// A provider exists only when its credentials are set, so a deployment without APNs keys still serves Android and web.
export function providersFromEnv(env: NodeJS.ProcessEnv = process.env): Providers {
  const providers: Providers = {};
  if (env.APNS_KEY_ID && env.APNS_TEAM_ID && env.APNS_PRIVATE_KEY && env.APNS_BUNDLE_ID) {
    providers.ios = createApns({
      keyId: env.APNS_KEY_ID,
      teamId: env.APNS_TEAM_ID,
      privateKey: env.APNS_PRIVATE_KEY,
      bundleId: env.APNS_BUNDLE_ID,
      sandbox: env.APNS_ENVIRONMENT === 'sandbox',
    });
  }
  if (env.FCM_SERVICE_ACCOUNT_JSON) {
    try {
      providers.android = createFcm(JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON) as FcmServiceAccount);
    } catch {
      console.error('FCM_SERVICE_ACCOUNT_JSON is not valid JSON');
    }
  }
  if (env.VAPID_PUBLIC_KEY && env.VAPID_PRIVATE_KEY) {
    providers.web = createWebPush({
      publicKey: env.VAPID_PUBLIC_KEY,
      privateKey: env.VAPID_PRIVATE_KEY,
      subject: env.API_BASE_URL || 'https://localhost',
    });
  }
  return providers;
}
