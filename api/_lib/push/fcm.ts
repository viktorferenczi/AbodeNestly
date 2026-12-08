import { importPKCS8, SignJWT } from 'jose';
import { SEND_TIMEOUT_MS, stringData, type PushMessage, type PushProvider, type PushResult } from './types.ts';

export type FcmServiceAccount = { project_id: string; client_email: string; private_key: string };

// FCM HTTP v1: an OAuth2 access token from a service-account JWT, cached until shortly before it expires.
export function createFcm(account: FcmServiceAccount, fetchFn: typeof fetch = fetch): PushProvider {
  let access: { value: string; expires: number } | undefined;

  async function accessToken(): Promise<string> {
    if (access && Date.now() < access.expires) return access.value;
    const key = await importPKCS8(account.private_key, 'RS256');
    const assertion = await new SignJWT({ scope: 'https://www.googleapis.com/auth/firebase.messaging' })
      .setProtectedHeader({ alg: 'RS256', typ: 'JWT' })
      .setIssuer(account.client_email)
      .setSubject(account.client_email)
      .setAudience('https://oauth2.googleapis.com/token')
      .setIssuedAt()
      .setExpirationTime('1h')
      .sign(key);
    const res = await fetchFn('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }),
      signal: AbortSignal.timeout(SEND_TIMEOUT_MS),
    });
    if (!res.ok) throw new Error(`fcm token ${res.status}`);
    const body = (await res.json()) as { access_token: string; expires_in: number };
    access = { value: body.access_token, expires: Date.now() + (body.expires_in - 120) * 1000 };
    return access.value;
  }

  return {
    async send(token: string, message: PushMessage): Promise<PushResult> {
      try {
        const res = await fetchFn(`https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`, {
          method: 'POST',
          headers: { authorization: `Bearer ${await accessToken()}`, 'content-type': 'application/json' },
          body: JSON.stringify({
            message: { token, notification: { title: message.title, body: message.body }, data: stringData(message), android: { priority: 'HIGH' } },
          }),
          signal: AbortSignal.timeout(SEND_TIMEOUT_MS),
        });
        if (res.ok) return 'ok';
        if (res.status === 404) return 'gone';
        if (res.status === 400) {
          const text = await res.text();
          return text.includes('INVALID_ARGUMENT') ? 'gone' : 'retry';
        }
        return 'retry';
      } catch (e) {
        console.error('fcm send', e);
        return 'retry';
      }
    },
  };
}
