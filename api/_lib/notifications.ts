import type { Queryable } from './queryable.ts';
import type { Providers, PushResult } from './push/index.ts';

export const BATCH_SIZE = 200;
// A notification that still fails after a day is given up on, so a dead provider cannot pile up rows forever.
const GIVE_UP_MS = 24 * 3600_000;
const CONCURRENCY = 10;

type Row = { id: string; user_id: string; type: string; title: string; body: string; data: Record<string, unknown> | null; created_at: Date | string };
type Device = { id: string; user_id: string; platform: 'ios' | 'android' | 'web'; token: string };

// Sends up to BATCH_SIZE unsent notifications to every device of the recipient and sets `sent_at`.
// Runs in one service-role transaction; `for update skip locked` keeps two overlapping runs from sending a row twice.
// Returns how many notifications reached at least one device.
export async function deliverNotifications(client: Queryable, providers: Providers, now: Date = new Date()): Promise<number> {
  const { rows } = (await client.query(
    `select id, user_id, type, title, body, data, created_at from notification
     where sent_at is null order by created_at limit $1 for update skip locked`,
    [BATCH_SIZE],
  )) as { rows: Row[] };
  if (rows.length === 0) return 0;

  const userIds = [...new Set(rows.map((r) => r.user_id))];
  const devices = (await client.query('select id, user_id, platform, token from device_token where user_id = any($1)', [userIds])) as {
    rows: Device[];
  };
  const byUser = new Map<string, Device[]>();
  for (const d of devices.rows) byUser.set(d.user_id, [...(byUser.get(d.user_id) ?? []), d]);

  const done: string[] = [];
  const gone: string[] = [];
  let sent = 0;

  async function deliver(row: Row): Promise<void> {
    const message = { type: row.type, title: row.title, body: row.body, data: row.data ?? {} };
    let delivered = false;
    let retry = false;
    for (const device of byUser.get(row.user_id) ?? []) {
      const provider = providers[device.platform];
      if (!provider) continue;
      let result: PushResult;
      try {
        result = await provider.send(device.token, message);
      } catch {
        result = 'retry';
      }
      if (result === 'ok') delivered = true;
      else if (result === 'gone') gone.push(device.id);
      else retry = true;
    }
    const expired = now.getTime() - new Date(row.created_at).getTime() > GIVE_UP_MS;
    if (!retry || expired) done.push(row.id);
    if (delivered) sent++;
  }

  for (let i = 0; i < rows.length; i += CONCURRENCY) {
    await Promise.all(rows.slice(i, i + CONCURRENCY).map(deliver));
  }

  if (gone.length) await client.query('delete from device_token where id = any($1)', [gone]);
  if (done.length) await client.query('update notification set sent_at = now() where id = any($1)', [done]);
  return sent;
}
