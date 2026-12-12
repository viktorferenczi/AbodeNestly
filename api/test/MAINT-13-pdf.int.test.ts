import type { AddressInfo } from 'node:net';
import type { Server } from 'node:http';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { createDevServer } from '../scripts/dev-server.ts';

type User = { token: string; id: string };

let server: Server;
let baseUrl: string;
let admin: pg.Pool;
let alice: User;
let bob: User;
let aliceHome: string;
let bobHome: string;

async function signUp(): Promise<User> {
  const res = await fetch(`${process.env.SUPABASE_URL}/auth/v1/signup`, {
    method: 'POST',
    headers: { apikey: process.env.SUPABASE_ANON_KEY ?? '', 'content-type': 'application/json' },
    body: JSON.stringify({ email: `m13-${crypto.randomUUID()}@example.com`, password: crypto.randomUUID() }),
  });
  if (!res.ok) throw new Error(`signup failed: ${res.status} ${await res.text()}`);
  const body = (await res.json()) as { access_token: string; user: { id: string } };
  return { token: body.access_token, id: body.user.id };
}

const call = (method: string, path: string, token: string | null, body?: unknown) =>
  fetch(`${baseUrl}${path}`, {
    method,
    headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

const createHousehold = async (user: User, name: string) =>
  ((await (await call('POST', '/households', user.token, { name })).json()) as { id: string }).id;

const seedLog = (household: string, doneAt: string, notes: string) =>
  admin.query('insert into maint_log (household_id, done_at, notes) values ($1, $2, $3)', [household, doneAt, notes]);

const exportPdf = (token: string | null, query: string) => call('GET', `/export/maintenance.pdf?${query}`, token);
const pdfText = async (res: Response) => Buffer.from(await res.arrayBuffer()).toString('latin1');

beforeAll(async () => {
  server = createDevServer();
  await new Promise<void>((resolve) => server.listen(0, resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  admin = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 1 });
  alice = await signUp();
  bob = await signUp();
  aliceHome = await createHousehold(alice, 'Alice home');
  bobHome = await createHousehold(bob, 'Bob home');
  await admin.query('update household set module_maintenance = true where id = any($1)', [[aliceHome, bobHome]]);
  await seedLog(aliceHome, '2026-01-10', 'January filter');
  await seedLog(aliceHome, '2026-03-05', 'March gutters');
  await seedLog(aliceHome, '2026-06-20', 'June roof');
  await seedLog(bobHome, '2026-03-05', 'Bob secret');
});

afterAll(async () => {
  await admin.end();
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('GET /export/maintenance.pdf (MAINT-13-api)', () => {
  it('MAINT-13: AC1: logs give a non-empty application/pdf', async () => {
    const res = await exportPdf(alice.token, `household_id=${aliceHome}`);
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('application/pdf');
    const text = await pdfText(res);
    expect(text.startsWith('%PDF-')).toBe(true);
    expect(text).toContain('January filter');
    expect(text).toContain('June roof');
    expect(text).not.toContain('Bob secret');
  });

  it('MAINT-13: AC2: from and to leave out entries outside the range', async () => {
    const text = await pdfText(await exportPdf(alice.token, `household_id=${aliceHome}&from=2026-02-01&to=2026-04-30`));
    expect(text).toContain('March gutters');
    expect(text).not.toContain('January filter');
    expect(text).not.toContain('June roof');
  });

  it('MAINT-13: AC3: no JWT is 401', async () => {
    expect((await exportPdf(null, `household_id=${aliceHome}`)).status).toBe(401);
  });

  it("MAINT-13: another household's export is 403", async () => {
    expect((await exportPdf(bob.token, `household_id=${aliceHome}`)).status).toBe(403);
  });

  it('MAINT-13: maintenance off is module_disabled', async () => {
    const carol = await signUp();
    const home = await createHousehold(carol, 'Carol home');
    await admin.query('update household set module_maintenance = false where id = $1', [home]);
    const res = await exportPdf(carol.token, `household_id=${home}`);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: { code: string } }).error.code).toBe('module_disabled');
  });
});
