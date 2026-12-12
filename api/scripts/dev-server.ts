// Local stand-in for Vercel's router: maps a URL path to a handler in api/ and bridges
// node:http to the Web Request/Response handlers. Used by `pnpm dev` and integration tests.
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { fileURLToPath } from 'node:url';
import attachmentSign from '../attachments/sign.ts';
import devices from '../devices/index.ts';
import deviceToken from '../devices/[token].ts';
import deliverNotifications from '../internal/cron/deliver-notifications.ts';
import maintenancePdf from '../export/maintenance.pdf.ts';
import health from '../health.ts';
import households from '../households/index.ts';
import householdModules from '../households/[id]/modules.ts';
import householdInvites from '../households/[id]/invites.ts';
import householdMember from '../households/[id]/members/[user_id].ts';
import acceptInvite from '../invites/[code]/accept.ts';
import listShare from '../lists/[id]/share.ts';
import pantryCanMake from '../pantry/can-make.ts';
import pantryUsage from '../pantry/usage.ts';
import maintenanceCosts from '../reports/maintenance-costs.ts';
import product from '../products/[barcode].ts';
import sharedList from '../shared/[token].ts';
import sync from '../sync.ts';
import taskConsumables from '../tasks/[id]/consumables-to-list.ts';
import taskDone from '../tasks/[id]/done.ts';
import templateApply from '../templates/[id]/apply.ts';

type Handler = (req: Request) => Promise<Response>;

const routes: Record<string, Handler> = {
  '/health': health,
  '/export/maintenance.pdf': maintenancePdf,
  '/households': households,
  '/attachments/sign': attachmentSign,
  '/devices': devices,
  '/internal/cron/deliver-notifications': deliverNotifications,
  '/pantry/can-make': pantryCanMake,
  '/pantry/usage': pantryUsage,
  '/reports/maintenance-costs': maintenanceCosts,
  '/sync': sync,
};

// Vercel's [param] routes, as path patterns.
const patterns: Array<[RegExp, Handler]> = [
  [/^\/devices\/[^/]+$/, deviceToken],
  [/^\/households\/[^/]+\/invites$/, householdInvites],
  [/^\/households\/[^/]+\/modules$/, householdModules],
  [/^\/households\/[^/]+\/members\/[^/]+$/, householdMember],
  [/^\/invites\/[^/]+\/accept$/, acceptInvite],
  [/^\/lists\/[^/]+\/share$/, listShare],
  [/^\/products\/[^/]+$/, product],
  [/^\/shared\/[^/]+$/, sharedList],
  [/^\/tasks\/[^/]+\/consumables-to-list$/, taskConsumables],
  [/^\/tasks\/[^/]+\/done$/, taskDone],
  [/^\/templates\/[^/]+\/apply$/, templateApply],
];

async function toRequest(req: IncomingMessage): Promise<Request> {
  const chunks: Buffer[] = [];
  for await (const chunk of req) chunks.push(chunk as Buffer);
  const body = chunks.length ? Buffer.concat(chunks) : undefined;
  const headers = new Headers();
  for (const [key, value] of Object.entries(req.headers)) {
    if (value !== undefined) headers.set(key, Array.isArray(value) ? value.join(', ') : value);
  }
  return new Request(`http://${req.headers.host ?? 'localhost'}${req.url ?? '/'}`, {
    method: req.method,
    headers,
    body: req.method === 'GET' || req.method === 'HEAD' ? undefined : body,
  });
}

async function send(res: ServerResponse, response: Response): Promise<void> {
  res.statusCode = response.status;
  response.headers.forEach((value, key) => res.setHeader(key, value));
  res.end(Buffer.from(await response.arrayBuffer()));
}

export function createDevServer(): Server {
  return createServer(async (req, res) => {
    const path = new URL(req.url ?? '/', 'http://localhost').pathname;
    const handler = routes[path] ?? patterns.find(([re]) => re.test(path))?.[1];
    if (!handler) {
      res.statusCode = 404;
      res.setHeader('content-type', 'application/json; charset=utf-8');
      res.end(JSON.stringify({ error: { code: 'not_found', message: `No route ${path}` } }));
      return;
    }
    await send(res, await handler(await toRequest(req)));
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 3000);
  createDevServer().listen(port, () => console.log(`api listening on http://localhost:${port}`));
}
