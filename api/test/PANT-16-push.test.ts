import { beforeEach, describe, expect, it, vi } from 'vitest';
import { isRegisterDeviceRequest } from '@abodenestly/contract';

vi.mock('../_lib/db.ts', () => ({ withUser: vi.fn(), withService: vi.fn() }));
const connect = vi.fn();
vi.mock('pg', () => ({ default: { Pool: vi.fn(() => ({ connect })) } }));

import { withService } from '../_lib/db.ts';
import { cleanToken, registerDevice } from '../_lib/devices.ts';
import { BATCH_SIZE, deliverNotifications } from '../_lib/notifications.ts';
import type { Providers, PushProvider, PushResult } from '../_lib/push/index.ts';
import { createHandler, secretMatches } from '../internal/cron/deliver-notifications.ts';

const provider = (result: PushResult): PushProvider & { calls: string[] } => {
  const calls: string[] = [];
  return {
    calls,
    send: async (token) => {
      calls.push(token);
      return result;
    },
  };
};

const row = (id: string, user_id = 'u1', created_at = '2026-12-08T06:00:00.000Z') => ({
  id,
  user_id,
  type: 'eat_soon',
  title: 'Milk expires soon',
  body: 'Milk',
  data: { pantry_item_id: 'p1' },
  created_at,
});

// A fake service client: the notification select, the device select, then the two writes.
function fakeClient(notifications: ReturnType<typeof row>[], devices: Array<{ id: string; user_id: string; platform: string; token: string }>) {
  const writes: Array<{ text: string; values: unknown[] }> = [];
  return {
    writes,
    query: async (text: string, values: unknown[] = []) => {
      if (text.startsWith('select') && text.includes('from notification')) return { rows: notifications };
      if (text.startsWith('select') && text.includes('from device_token')) return { rows: devices };
      writes.push({ text, values });
      return { rows: [] };
    },
  };
}

const NOW = new Date('2026-12-08T07:00:00.000Z');

describe('cron secret (PANT-16-api)', () => {
  beforeEach(() => {
    vi.mocked(withService).mockReset();
    process.env.CRON_SECRET = 'right-secret';
  });

  it('PANT-16: AC3: a wrong, missing or empty secret is 401 and nothing is read or sent', async () => {
    const send = vi.fn();
    const handler = createHandler(() => ({ ios: { send } }));
    const attempts: Array<Record<string, string>> = [{ 'x-cron-secret': 'wrong' }, {}, { 'x-cron-secret': '' }, { authorization: 'Bearer wrong' }];
    for (const headers of attempts) {
      const res = await handler(new Request('http://x/internal/cron/deliver-notifications', { method: 'POST', headers }));
      expect(res.status).toBe(401);
    }
    expect(withService).not.toHaveBeenCalled();
    expect(send).not.toHaveBeenCalled();
  });

  it('PANT-16: with no CRON_SECRET configured every request is 401', async () => {
    delete process.env.CRON_SECRET;
    const res = await createHandler(() => ({}))(new Request('http://x/c', { method: 'POST', headers: { 'x-cron-secret': 'anything' } }));
    expect(res.status).toBe(401);
  });

  it('PANT-16: the right secret, as x-cron-secret or as the Bearer token Vercel cron sends, runs delivery', async () => {
    vi.mocked(withService).mockResolvedValue(3);
    const handler = createHandler(() => ({}));
    const a = await handler(new Request('http://x/c', { method: 'POST', headers: { 'x-cron-secret': 'right-secret' } }));
    expect(await a.json()).toEqual({ sent: 3 });
    const b = await handler(new Request('http://x/c', { method: 'GET', headers: { authorization: 'Bearer right-secret' } }));
    expect(b.status).toBe(200);
  });

  it('PANT-16: secretMatches compares exact values only', () => {
    expect(secretMatches('abc', 'abc')).toBe(true);
    expect(secretMatches('abc', 'abd')).toBe(false);
    expect(secretMatches('abc', 'abcd')).toBe(false);
    expect(secretMatches(null, 'abc')).toBe(false);
    expect(secretMatches('abc', undefined)).toBe(false);
  });
});

describe('deliverNotifications (PANT-16-api)', () => {
  it('PANT-16: AC4: an unsent row with a device is sent and marked sent', async () => {
    const ios = provider('ok');
    const client = fakeClient([row('n1')], [{ id: 'd1', user_id: 'u1', platform: 'ios', token: 'tok-ios' }]);
    expect(await deliverNotifications(client, { ios }, NOW)).toBe(1);
    expect(ios.calls).toEqual(['tok-ios']);
    expect(client.writes).toHaveLength(1);
    expect(client.writes[0]!.text).toContain('update notification set sent_at');
    expect(client.writes[0]!.values).toEqual([['n1']]);
  });

  it('PANT-16: every platform of the user gets it; other users devices do not', async () => {
    const providers: Providers = { ios: provider('ok'), android: provider('ok'), web: provider('ok') };
    const client = fakeClient(
      [row('n1')],
      [
        { id: 'd1', user_id: 'u1', platform: 'ios', token: 'a' },
        { id: 'd2', user_id: 'u1', platform: 'android', token: 'b' },
        { id: 'd3', user_id: 'u1', platform: 'web', token: 'c' },
        { id: 'd4', user_id: 'u2', platform: 'ios', token: 'other' },
      ],
    );
    expect(await deliverNotifications(client, providers, NOW)).toBe(1);
    expect((providers.ios as ReturnType<typeof provider>).calls).toEqual(['a']);
    expect((providers.android as ReturnType<typeof provider>).calls).toEqual(['b']);
    expect((providers.web as ReturnType<typeof provider>).calls).toEqual(['c']);
  });

  it('PANT-16: a gone token is deleted; a transient failure leaves the row unsent for the next run', async () => {
    const client = fakeClient(
      [row('n1'), row('n2', 'u2')],
      [
        { id: 'd1', user_id: 'u1', platform: 'ios', token: 'dead' },
        { id: 'd2', user_id: 'u2', platform: 'android', token: 'flaky' },
      ],
    );
    const sent = await deliverNotifications(client, { ios: provider('gone'), android: provider('retry') }, NOW);
    expect(sent).toBe(0);
    const del = client.writes.find((w) => w.text.includes('delete from device_token'));
    expect(del?.values).toEqual([['d1']]);
    // n1 had no live outcome to retry (token gone) so it is finished; n2 is retried.
    const upd = client.writes.find((w) => w.text.includes('update notification'));
    expect(upd?.values).toEqual([['n1']]);
  });

  it('PANT-16: a row that kept failing for over a day is given up on', async () => {
    const client = fakeClient([row('old', 'u1', '2026-12-06T00:00:00.000Z')], [{ id: 'd1', user_id: 'u1', platform: 'ios', token: 't' }]);
    await deliverNotifications(client, { ios: provider('retry') }, NOW);
    expect(client.writes.find((w) => w.text.includes('update notification'))?.values).toEqual([['old']]);
  });

  it('PANT-16: a user with no device, or a platform with no provider, is marked sent and counts as not sent', async () => {
    const client = fakeClient(
      [row('n1'), row('n2', 'u2')],
      [{ id: 'd1', user_id: 'u2', platform: 'web', token: 't' }],
    );
    expect(await deliverNotifications(client, { ios: provider('ok') }, NOW)).toBe(0);
    expect(client.writes.find((w) => w.text.includes('update notification'))?.values).toEqual([['n1', 'n2']]);
  });

  it('PANT-16: nothing unsent does nothing', async () => {
    const client = fakeClient([], []);
    expect(await deliverNotifications(client, {}, NOW)).toBe(0);
    expect(client.writes).toEqual([]);
    expect(BATCH_SIZE).toBe(200);
  });

  it('PANT-16: a provider that throws is a retry, not a crash', async () => {
    const boom: PushProvider = { send: async () => Promise.reject(new Error('network')) };
    const client = fakeClient([row('n1')], [{ id: 'd1', user_id: 'u1', platform: 'ios', token: 't' }]);
    expect(await deliverNotifications(client, { ios: boom }, NOW)).toBe(0);
    expect(client.writes).toEqual([]);
  });
});

describe('device registration (PANT-16-api)', () => {
  it('PANT-16: the body guard accepts the three platforms and rejects the rest', () => {
    for (const platform of ['ios', 'android', 'web']) expect(isRegisterDeviceRequest({ platform, token: 't' })).toBe(true);
    for (const v of [null, {}, { platform: 'desktop', token: 't' }, { platform: 'ios' }, { platform: 'ios', token: 5 }, []]) {
      expect(isRegisterDeviceRequest(v)).toBe(false);
    }
  });

  it('PANT-16: an empty or oversized token is a validation error', () => {
    expect(() => cleanToken('   ')).toThrow();
    expect(() => cleanToken('x'.repeat(4097))).toThrow();
    expect(cleanToken('  abc ')).toBe('abc');
  });

  it('PANT-16: a token owned by another account (RLS 42501) rolls back to the savepoint and reports false', async () => {
    const seen: string[] = [];
    const client = {
      query: async (text: string) => {
        seen.push(text.split(/\s+/)[0]!);
        if (text.startsWith('insert')) throw Object.assign(new Error('rls'), { code: '42501' });
        return { rows: [] };
      },
    };
    expect(await registerDevice(client, 'u1', { platform: 'ios', token: 't' })).toBe(false);
    expect(seen).toEqual(['savepoint', 'insert', 'rollback']);
  });

  it('PANT-16: any other database error is not swallowed', async () => {
    const client = {
      query: async (text: string) => {
        if (text.startsWith('insert')) throw Object.assign(new Error('down'), { code: '08006' });
        return { rows: [] };
      },
    };
    await expect(registerDevice(client, 'u1', { platform: 'ios', token: 't' })).rejects.toThrow('down');
  });
});
