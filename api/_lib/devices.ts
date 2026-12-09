import { MAX_DEVICE_TOKEN_LENGTH, type RegisterDeviceRequest } from '@abodenestly/contract';
import { withService } from './db.ts';
import { ApiError } from './errors.ts';
import type { Queryable } from './queryable.ts';

export function cleanToken(token: string): string {
  const trimmed = token.trim();
  if (!trimmed || trimmed.length > MAX_DEVICE_TOKEN_LENGTH) {
    throw new ApiError(400, 'validation', `token must be 1 to ${MAX_DEVICE_TOKEN_LENGTH} characters`);
  }
  return trimmed;
}

// Runs inside withUser, so RLS limits it to the caller's rows. Returns false when the token already belongs to
// another account (a shared handset): RLS hides that row, which makes the conflict update fail with 42501.
export async function registerDevice(client: Queryable, userId: string, body: RegisterDeviceRequest): Promise<boolean> {
  const token = cleanToken(body.token);
  await client.query('savepoint register_device');
  try {
    await client.query(
      `insert into device_token (user_id, platform, token) values ($1, $2, $3)
       on conflict (token) do update set platform = excluded.platform, last_seen = now()`,
      [userId, body.platform, token],
    );
    return true;
  } catch (e) {
    if ((e as { code?: string }).code !== '42501') throw e;
    await client.query('rollback to savepoint register_device');
    return false;
  }
}

// Whoever presents the token holds the device, so it moves to the signed-in user. The one service-role write outside cron,
// confined to this statement.
export async function reassignDevice(userId: string, body: RegisterDeviceRequest): Promise<void> {
  const token = cleanToken(body.token);
  await withService((client) =>
    client.query(
      `insert into device_token (user_id, platform, token) values ($1, $2, $3)
       on conflict (token) do update set user_id = excluded.user_id, platform = excluded.platform, last_seen = now()`,
      [userId, body.platform, token],
    ),
  );
}

export async function unregisterDevice(client: Queryable, token: string): Promise<void> {
  await client.query('delete from device_token where token = $1', [cleanToken(token)]);
}
