import { verifyJwt } from '../_lib/auth.ts';
import { loadCanMake } from '../_lib/canMake.ts';
import { withUser } from '../_lib/db.ts';
import { ApiError } from '../_lib/errors.ts';
import { errorResponse, json } from '../_lib/http.ts';
import { isUuid } from '../_lib/invites.ts';

export const config = { runtime: 'nodejs' };

// GET /pantry/can-make?household_id= — recipes whose ingredients are all in stock (SPEC §7, PANT-12).
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'GET') throw new ApiError(405, 'method_not_allowed', 'Use GET');
    const { claims } = await verifyJwt(req);
    const householdId = new URL(req.url).searchParams.get('household_id') ?? '';
    if (!isUuid(householdId)) throw new ApiError(400, 'validation', 'household_id must be a UUID');
    return json(await withUser(claims, (client) => loadCanMake(client, householdId.toLowerCase())));
  } catch (e) {
    return errorResponse(e);
  }
}
