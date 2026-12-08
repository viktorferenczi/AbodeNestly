import { isConsumablesToListRequest } from '@abodenestly/contract';
import { verifyJwt } from '../../_lib/auth.ts';
import { sendConsumablesToList } from '../../_lib/consumables.ts';
import { withUser } from '../../_lib/db.ts';
import { ApiError } from '../../_lib/errors.ts';
import { errorResponse, json, parseJson, pathSegment } from '../../_lib/http.ts';
import { isUuid } from '../../_lib/invites.ts';

export const config = { runtime: 'nodejs' };

// POST /tasks/{id}/consumables-to-list — puts a task's consumables on a shopping list (SPEC §7, §9 X3, MAINT-16).
// Auth before body validation so a missing JWT is 401 whatever the body.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'POST') throw new ApiError(405, 'method_not_allowed', 'Use POST');
    const { sub, claims } = await verifyJwt(req);
    const taskId = pathSegment(req, 1);
    if (!isUuid(taskId)) throw new ApiError(400, 'validation', 'Task id must be a UUID');
    const { list_id: listId } = await parseJson(req, isConsumablesToListRequest);
    return json(await withUser(claims, (c) => sendConsumablesToList(c, sub, taskId.toLowerCase(), listId.toLowerCase())));
  } catch (e) {
    return errorResponse(e);
  }
}
