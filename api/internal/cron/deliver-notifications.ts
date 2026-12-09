import { timingSafeEqual } from 'node:crypto';
import type { DeliverNotificationsResponse } from '@abodenestly/contract';
import { withService } from '../../_lib/db.ts';
import { ApiError } from '../../_lib/errors.ts';
import { errorResponse, json } from '../../_lib/http.ts';
import { deliverNotifications } from '../../_lib/notifications.ts';
import { providersFromEnv, type Providers } from '../../_lib/push/index.ts';

export const config = { runtime: 'nodejs' };

export function secretMatches(given: string | null, expected: string | undefined): boolean {
  if (!given || !expected) return false;
  const a = Buffer.from(given);
  const b = Buffer.from(expected);
  return a.length === b.length && timingSafeEqual(a, b);
}

// SPEC §7 names the `x-cron-secret` header; Vercel's own cron cannot set headers and sends `Authorization: Bearer $CRON_SECRET` (as a GET).
export function cronSecret(req: Request): string | null {
  return req.headers.get('x-cron-secret') ?? /^Bearer (\S+)$/i.exec(req.headers.get('authorization') ?? '')?.[1] ?? null;
}

export function createHandler(getProviders: () => Providers = providersFromEnv) {
  // POST /internal/cron/deliver-notifications — Vercel cron; sends unsent notification rows (SPEC §7, §10, PANT-16).
  return async function handler(req: Request): Promise<Response> {
    try {
      if (req.method !== 'POST' && req.method !== 'GET') throw new ApiError(405, 'method_not_allowed', 'Use POST');
      // Checked before any connection or provider exists: a wrong secret sends nothing.
      if (!secretMatches(cronSecret(req), process.env.CRON_SECRET)) {
        throw new ApiError(401, 'unauthorized', 'Invalid cron secret');
      }
      const providers = getProviders();
      const sent = await withService((client) => deliverNotifications(client, providers));
      const body: DeliverNotificationsResponse = { sent };
      return json(body);
    } catch (e) {
      return errorResponse(e);
    }
  };
}

export default createHandler();
