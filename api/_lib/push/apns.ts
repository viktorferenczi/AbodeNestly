import { connect } from 'node:http2';
import { importPKCS8, SignJWT } from 'jose';
import { SEND_TIMEOUT_MS, stringData, type PushMessage, type PushProvider, type PushResult } from './types.ts';

export type ApnsConfig = { keyId: string; teamId: string; privateKey: string; bundleId: string; sandbox: boolean };

// Token auth: one ES256 JWT per hour at most (Apple rejects tokens refreshed more often than every 20 minutes).
export function createApns(config: ApnsConfig): PushProvider {
  let jwt: { value: string; at: number } | undefined;
  const origin = config.sandbox ? 'https://api.sandbox.push.apple.com' : 'https://api.push.apple.com';

  async function token(): Promise<string> {
    if (jwt && Date.now() - jwt.at < 40 * 60_000) return jwt.value;
    const key = await importPKCS8(config.privateKey.replace(/\\n/g, '\n'), 'ES256');
    const value = await new SignJWT({}).setProtectedHeader({ alg: 'ES256', kid: config.keyId }).setIssuer(config.teamId).setIssuedAt().sign(key);
    jwt = { value, at: Date.now() };
    return value;
  }

  return {
    async send(deviceToken: string, message: PushMessage): Promise<PushResult> {
      let bearer: string;
      try {
        bearer = await token();
      } catch (e) {
        console.error('apns auth', e);
        return 'retry';
      }
      const body = JSON.stringify({ aps: { alert: { title: message.title, body: message.body }, sound: 'default' }, ...stringData(message) });
      return new Promise<PushResult>((resolve) => {
        const session = connect(origin);
        let done = false;
        const finish = (r: PushResult) => {
          if (done) return;
          done = true;
          session.close();
          resolve(r);
        };
        session.on('error', () => finish('retry'));
        session.setTimeout(SEND_TIMEOUT_MS, () => finish('retry'));
        const req = session.request({
          ':method': 'POST',
          ':path': `/3/device/${deviceToken}`,
          authorization: `bearer ${bearer}`,
          'apns-topic': config.bundleId,
          'apns-push-type': 'alert',
          'content-type': 'application/json',
        });
        let status = 0;
        let text = '';
        req.on('response', (h) => (status = Number(h[':status'])));
        req.on('data', (c: Buffer) => (text += c.toString()));
        req.on('end', () => {
          if (status === 200) return finish('ok');
          const reason = (() => {
            try {
              return (JSON.parse(text) as { reason?: string }).reason ?? '';
            } catch {
              return '';
            }
          })();
          if (status === 410 || reason === 'BadDeviceToken' || reason === 'Unregistered' || reason === 'DeviceTokenNotForTopic') return finish('gone');
          finish('retry');
        });
        req.on('error', () => finish('retry'));
        req.end(body);
      });
    },
  };
}
