import type { DevicePlatform } from '@abodenestly/contract';

export type PushMessage = { type: string; title: string; body: string; data: Record<string, unknown> };

// ok: delivered. gone: the platform says the token is dead, so it is deleted. retry: a transient failure, try the next run.
export type PushResult = 'ok' | 'gone' | 'retry';

export interface PushProvider {
  send(token: string, message: PushMessage): Promise<PushResult>;
}

// A platform with no provider (its credentials are not configured) is skipped.
export type Providers = Partial<Record<DevicePlatform, PushProvider>>;

export const SEND_TIMEOUT_MS = 5000;

// Data payload values are strings on FCM and APNs custom keys; one shape for all three.
export function stringData(message: PushMessage): Record<string, string> {
  const out: Record<string, string> = { type: message.type };
  for (const [k, v] of Object.entries(message.data)) out[k] = typeof v === 'string' ? v : JSON.stringify(v);
  return out;
}
