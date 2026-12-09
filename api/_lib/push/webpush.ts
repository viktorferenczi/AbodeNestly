import webpush from 'web-push';
import { SEND_TIMEOUT_MS, type PushMessage, type PushProvider, type PushResult } from './types.ts';

export type VapidConfig = { publicKey: string; privateKey: string; subject: string };

// The stored token of a web device is the JSON of its PushSubscription.
export function createWebPush(config: VapidConfig): PushProvider {
  return {
    async send(token: string, message: PushMessage): Promise<PushResult> {
      let subscription: webpush.PushSubscription;
      try {
        subscription = JSON.parse(token) as webpush.PushSubscription;
      } catch {
        return 'gone';
      }
      try {
        await webpush.sendNotification(
          subscription,
          JSON.stringify({ type: message.type, title: message.title, body: message.body, data: message.data }),
          { vapidDetails: { subject: config.subject, publicKey: config.publicKey, privateKey: config.privateKey }, timeout: SEND_TIMEOUT_MS, TTL: 86400 },
        );
        return 'ok';
      } catch (e) {
        const status = (e as { statusCode?: number }).statusCode;
        if (status === 404 || status === 410) return 'gone';
        return 'retry';
      }
    },
  };
}
