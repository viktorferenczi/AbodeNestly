import { isIsoDate } from '@abodenestly/contract';
import { verifyJwt } from '../_lib/auth.ts';
import { withUser } from '../_lib/db.ts';
import { ApiError } from '../_lib/errors.ts';
import { errorResponse } from '../_lib/http.ts';
import { isUuid } from '../_lib/invites.ts';
import { exportMaintenancePdf } from '../_lib/maintenanceExport.ts';

export const config = { runtime: 'nodejs' };

// GET /export/maintenance.pdf?household_id=&from=&to= — the maintenance log as a PDF (SPEC §7, MAINT-13).
// Auth before parameter validation so a missing JWT is 401 whatever the query.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'GET') throw new ApiError(405, 'method_not_allowed', 'Use GET');
    const { claims } = await verifyJwt(req);
    const q = new URL(req.url).searchParams;
    const householdId = q.get('household_id') ?? '';
    if (!isUuid(householdId)) throw new ApiError(400, 'validation', 'household_id must be a UUID');
    const from = q.get('from');
    const to = q.get('to');
    if ((from !== null && !isIsoDate(from)) || (to !== null && !isIsoDate(to))) {
      throw new ApiError(400, 'validation', 'from and to must be dates (YYYY-MM-DD)');
    }
    if (from !== null && to !== null && from > to) throw new ApiError(400, 'validation', 'from must not be after to');
    const pdf = await withUser(claims, (c) => exportMaintenancePdf(c, householdId.toLowerCase(), from, to));
    return new Response(new Uint8Array(pdf), {
      status: 200,
      headers: {
        'content-type': 'application/pdf',
        'content-disposition': 'attachment; filename="maintenance-log.pdf"',
        'cache-control': 'private, no-store',
      },
    });
  } catch (e) {
    return errorResponse(e);
  }
}
