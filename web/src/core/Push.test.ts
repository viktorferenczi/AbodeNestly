import { describe, expect, it } from 'vitest';
import { FakeApiClient } from './api/FakeApiClient.ts';
import { enablePush, registerPush, type PushDeps, type PushPermission } from './Push.ts';

function deps(permission: PushPermission, over: Partial<PushDeps> = {}) {
  const api = new FakeApiClient();
  let current = permission;
  const subscribed: string[] = [];
  const d: PushDeps = {
    api,
    vapidKey: 'key',
    permission: () => current,
    requestPermission: async () => (current = 'granted'),
    subscribe: async (key) => {
      subscribed.push(key);
      return '{"endpoint":"https://push.example/1"}';
    },
    ...over,
  };
  return { d, api, subscribed };
}

describe('registerPush (PANT-16 AC1)', () => {
  it('granted: subscribes and posts the web token', async () => {
    const { d, api, subscribed } = deps('granted');
    expect(await registerPush(d)).toBe('registered');
    expect(subscribed).toEqual(['key']);
    expect(api.registerDeviceCalls).toEqual([{ platform: 'web', token: '{"endpoint":"https://push.example/1"}' }]);
  });

  it('not granted or unsupported or no key: nothing is subscribed or sent', async () => {
    for (const [permission, over, outcome] of [
      ['default', {}, 'not-granted'],
      ['denied', {}, 'not-granted'],
      ['unsupported', {}, 'unsupported'],
      ['granted', { vapidKey: undefined }, 'unsupported'],
    ] as const) {
      const { d, api, subscribed } = deps(permission, over);
      expect(await registerPush(d)).toBe(outcome);
      expect(subscribed).toEqual([]);
      expect(api.registerDeviceCalls).toEqual([]);
    }
  });

  it('a failing subscription or a rejected call is failed, not a crash', async () => {
    expect(await registerPush(deps('granted', { subscribe: async () => Promise.reject(new Error('x')) }).d)).toBe('failed');
    expect(await registerPush(deps('granted', { subscribe: async () => null }).d)).toBe('failed');
    const { d, api } = deps('granted');
    api.registerDeviceResult = { ok: false, error: { code: 'network' } };
    expect(await registerPush(d)).toBe('failed');
  });

  it('enablePush asks once from default, then registers', async () => {
    const { d, api } = deps('default');
    expect(await enablePush(d)).toBe('registered');
    expect(api.registerDeviceCalls).toHaveLength(1);
  });

  it('enablePush does not ask again once denied', async () => {
    let asked = 0;
    const { d } = deps('denied', { requestPermission: async () => (asked++, 'denied') });
    expect(await enablePush(d)).toBe('not-granted');
    expect(asked).toBe(0);
  });
});
