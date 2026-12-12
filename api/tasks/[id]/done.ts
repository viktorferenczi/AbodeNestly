import { isMaintLogInput } from '@abodenestly/contract';
import { verifyJwt } from '../../_lib/auth.ts';
import { withUser } from '../../_lib/db.ts';
import { completeTask } from '../../_lib/done.ts';
import { ApiError } from '../../_lib/errors.ts';
import { errorResponse, json, parseJson, pathSegment } from '../../_lib/http.ts';
import { isUuid } from '../../_lib/invites.ts';

export const config = { runtime: 'nodejs' };

// POST /tasks/{id}/done — records a finished job and rolls next_due of a recurring task (SPEC §7, MAINT-05).
// Auth before body validation so a missing JWT is 401 whatever the body.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'POST') throw new ApiError(405, 'method_not_allowed', 'Use POST');
    const { sub, claims } = await verifyJwt(req);
    const taskId = pathSegment(req, 1);
    if (!isUuid(taskId)) throw new ApiError(400, 'validation', 'Task id must be a UUID');
    const input = await parseJson(req, isMaintLogInput);
    const normalised = {
      ...input,
      done_by: input.done_by?.toLowerCase() ?? input.done_by,
      contractor_id: input.contractor_id?.toLowerCase() ?? input.contractor_id,
    };
    return json(await withUser(claims, (c) => completeTask(c, sub, taskId.toLowerCase(), normalised)));
  } catch (e) {
    return errorResponse(e);
  }
}
