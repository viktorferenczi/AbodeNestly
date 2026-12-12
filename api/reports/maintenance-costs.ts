import { verifyJwt } from '../_lib/auth.ts';
import { loadCostReport } from '../_lib/costs.ts';
import { withUser } from '../_lib/db.ts';
import { ApiError } from '../_lib/errors.ts';
import { errorResponse, json } from '../_lib/http.ts';
import { isUuid } from '../_lib/invites.ts';

export const config = { runtime: 'nodejs' };

// GET /reports/maintenance-costs?household_id=&year=&asset_id= — upkeep cost per year, asset and month (SPEC §7, MAINT-10).
// Auth before parameter validation so a missing JWT is 401 whatever the query.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'GET') throw new ApiError(405, 'method_not_allowed', 'Use GET');
    const { claims } = await verifyJwt(req);
    const q = new URL(req.url).searchParams;
    const householdId = q.get('household_id') ?? '';
    if (!isUuid(householdId)) throw new ApiError(400, 'validation', 'household_id must be a UUID');
    const rawYear = q.get('year');
    const year = rawYear === null ? new Date().getUTCFullYear() : Number(rawYear);
    if (!/^\d{4}$/.test(String(rawYear ?? year)) || !Number.isInteger(year) || year < 1900) {
      throw new ApiError(400, 'validation', 'year must be a four-digit year');
    }
    const assetId = q.get('asset_id');
    if (assetId !== null && !isUuid(assetId)) throw new ApiError(400, 'validation', 'asset_id must be a UUID');
    return json(await withUser(claims, (c) => loadCostReport(c, householdId.toLowerCase(), year, assetId?.toLowerCase() ?? null)));
  } catch (e) {
    return errorResponse(e);
  }
}
