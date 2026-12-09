import { verifyJwt } from '../_lib/auth.ts';
import { withUser } from '../_lib/db.ts';
import { unregisterDevice } from '../_lib/devices.ts';
import { ApiError } from '../_lib/errors.ts';
import { errorResponse, pathSegment } from '../_lib/http.ts';

export const config = { runtime: 'nodejs' };

// DELETE /devices/{token} — unregister the caller's push token (SPEC §7, PANT-16). 204 even when it was not there.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'DELETE') throw new ApiError(405, 'method_not_allowed', 'Use DELETE');
    const { claims } = await verifyJwt(req);
    const token = pathSegment(req, 1);
    await withUser(claims, (client) => unregisterDevice(client, token));
    return new Response(null, { status: 204 });
  } catch (e) {
    return errorResponse(e);
  }
}
