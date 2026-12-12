import { isApplyTemplateRequest } from '@abodenestly/contract';
import { verifyJwt } from '../../_lib/auth.ts';
import { withUser } from '../../_lib/db.ts';
import { ApiError } from '../../_lib/errors.ts';
import { errorResponse, json, parseJson, pathSegment } from '../../_lib/http.ts';
import { isUuid } from '../../_lib/invites.ts';
import { applyTemplate } from '../../_lib/templates.ts';

export const config = { runtime: 'nodejs' };

// POST /templates/{id}/apply — creates a task per template item (SPEC §7, MAINT-12). The body is optional.
// Auth before body validation so a missing JWT is 401 whatever the body.
export default async function handler(req: Request): Promise<Response> {
  try {
    if (req.method !== 'POST') throw new ApiError(405, 'method_not_allowed', 'Use POST');
    const { claims } = await verifyJwt(req);
    const templateId = pathSegment(req, 1);
    if (!isUuid(templateId)) throw new ApiError(400, 'validation', 'Template id must be a UUID');
    const body = (await req.clone().text()).trim() === '' ? {} : await parseJson(req, isApplyTemplateRequest);
    const request = { house_id: body.house_id?.toLowerCase(), household_id: body.household_id?.toLowerCase() };
    return json(await withUser(claims, (c) => applyTemplate(c, templateId.toLowerCase(), request)));
  } catch (e) {
    return errorResponse(e);
  }
}
