import { isRegisterDeviceRequest } from '@abodenestly/contract';
import { verifyJwt } from '../_lib/auth.ts';
import { withUser } from '../_lib/db.ts';
import { reassignDevice, registerDevice } from '../_lib/devices.ts';
import { ApiError } from '../_lib/errors.ts';
import { errorResponse, parseJson } from '../_lib/http.ts';

export const config = { runtime: 'nodejs' };

// POST /devices — register this install's push token for the caller (SPEC §7, PANT-16). 204: nothing to return.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'POST') throw new ApiError(405, 'method_not_allowed', 'Use POST');
    const { sub, claims } = await verifyJwt(req);
    const body = await parseJson(req, isRegisterDeviceRequest);
    const stored = await withUser(claims, (client) => registerDevice(client, sub, body));
    if (!stored) await reassignDevice(sub, body);
    return new Response(null, { status: 204 });
  } catch (e) {
    return errorResponse(e);
  }
}
