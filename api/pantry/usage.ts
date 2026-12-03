import { verifyJwt } from '../_lib/auth.ts';
import { withUser } from '../_lib/db.ts';
import { ApiError } from '../_lib/errors.ts';
import { errorResponse, json } from '../_lib/http.ts';
import { isUuid } from '../_lib/invites.ts';
import { loadUsage } from '../_lib/usage.ts';

export const config = { runtime: 'nodejs' };

// GET /pantry/usage?household_id= — average weekly consumption per item (SPEC §7, PANT-11).
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'GET') throw new ApiError(405, 'method_not_allowed', 'Use GET');
    const { claims } = await verifyJwt(req);
    const householdId = new URL(req.url).searchParams.get('household_id') ?? '';
    if (!isUuid(householdId)) throw new ApiError(400, 'validation', 'household_id must be a UUID');
    return json(await withUser(claims, (client) => loadUsage(client, householdId.toLowerCase())));
  } catch (e) {
    return errorResponse(e);
  }
}
