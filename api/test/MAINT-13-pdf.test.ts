import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('../_lib/auth.ts', async () => {
  const { ApiError } = await import('../_lib/errors.ts');
  return {
    verifyJwt: vi.fn(async (req: Request) => {
      if (!req.headers.get('authorization')) throw new ApiError(401, 'unauthorized', 'no token');
      return { sub: 'user-1', claims: { sub: 'user-1' }, token: 'tok' };
    }),
  };
});
vi.mock('../_lib/db.ts', () => ({ withUser: vi.fn() }));
vi.mock('pg', () => ({ default: { Pool: vi.fn(() => ({ connect: vi.fn() })) } }));

import handler from '../export/maintenance.pdf.ts';
import { withUser } from '../_lib/db.ts';
import { buildPdf, escapePdfText, wrap } from '../_lib/pdf.ts';
import { exportLines, exportMaintenancePdf } from '../_lib/maintenanceExport.ts';

const HOME = '5d1e7a90-3b2c-4f68-9a01-c7e8d9f0a1b2';
const errCode = async (res: Response) => ((await res.json()) as { error: { code: string } }).error.code;
const text = (b: Buffer) => b.toString('latin1');

describe('buildPdf', () => {
  it('MAINT-13: AC1: the body starts with the PDF marker, ends with EOF and is not empty', () => {
    const pdf = buildPdf([{ text: 'Hello' }]);
    expect(text(pdf).startsWith('%PDF-1.4\n')).toBe(true);
    expect(text(pdf).trimEnd().endsWith('%%EOF')).toBe(true);
    expect(pdf.length).toBeGreaterThan(200);
  });

  it('MAINT-13: every xref offset points at its object', () => {
    const s = text(buildPdf(Array.from({ length: 200 }, (_, i) => ({ text: `line ${i}` }))));
    const start = Number(/startxref\n(\d+)\n/.exec(s)?.[1]);
    expect(s.slice(start, start + 4)).toBe('xref');
    const entries = [...s.slice(start).matchAll(/^(\d{10}) 00000 n $/gm)].map((m) => Number(m[1]));
    expect(entries.length).toBeGreaterThan(5);
    entries.forEach((off, i) => expect(s.slice(off, off + `${i + 1} 0 obj`.length)).toBe(`${i + 1} 0 obj`));
  });

  it('MAINT-13: an empty document is still one valid page, and long ones paginate', () => {
    expect(text(buildPdf([]))).toContain('/Count 1');
    expect(text(buildPdf(Array.from({ length: 120 }, () => ({ text: 'x' }))))).toContain('/Count 3');
  });

  it('MAINT-13: the stream length matches the stream bytes', () => {
    const s = text(buildPdf([{ text: 'Hello (world)' }]));
    const m = /<< \/Length (\d+) >>\nstream\n([\s\S]*?)\nendstream/.exec(s);
    expect(Number(m?.[1])).toBe(m?.[2]?.length);
  });
});

describe('escapePdfText and wrap', () => {
  it('MAINT-13: escapes the string specials, replaces control and non-Latin-1 characters', () => {
    expect(escapePdfText('a (b) \\ c\nd ✓ é')).toBe('a \\(b\\) \\\\ c d ? é');
  });
  it('MAINT-13: wraps at spaces with an indent, and breaks a word longer than the line', () => {
    const lines = wrap('word '.repeat(40), 30);
    expect(lines.every((l) => l.length <= 30)).toBe(true);
    expect(lines[1]?.startsWith('    ')).toBe(true);
    expect(wrap('x'.repeat(100), 30).every((l) => l.length <= 30)).toBe(true);
  });
});

describe('exportLines', () => {
  const rows = [
    { done_at: new Date(2026, 0, 5), task_title: 'Service boiler', asset_name: 'Boiler', contractor_name: 'Acme Heating', cost: '120.5', notes: 'New filter' },
    { done_at: '2026-02-03', task_title: null, asset_name: null, contractor_name: null, cost: null, notes: null },
  ];
  it('MAINT-13: lists date, job, cost, asset, contractor and notes', () => {
    const joined = exportLines(rows, 'Home', 'EUR', null, null).map((l) => l.text).join('\n');
    expect(joined).toContain('2026-01-05 - Service boiler - 120.50 EUR');
    expect(joined).toContain('Asset: Boiler / Contractor: Acme Heating');
    expect(joined).toContain('New filter');
    expect(joined).toContain('2026-02-03 - Job');
    expect(joined).toContain('2 entries');
  });
  it('MAINT-13: the header names the range', () => {
    expect(exportLines([], 'Home', 'EUR', '2026-01-01', '2026-03-31')[1]?.text).toBe('Home - 2026-01-01 to 2026-03-31');
    expect(exportLines([], 'Home', 'EUR', null, null)[1]?.text).toBe('Home - all entries');
  });
});

function fakeClient(...answers: Array<Array<Record<string, unknown>>>) {
  const queries: Array<{ text: string; values?: unknown[] }> = [];
  return {
    queries,
    query: vi.fn(async (t: string, values?: unknown[]) => {
      queries.push({ text: t, values });
      return { rows: answers.shift() ?? [] };
    }),
  };
}

describe('exportMaintenancePdf', () => {
  it('MAINT-13: AC2: from and to go to the query as an inclusive date range', async () => {
    const client = fakeClient([{ name: 'Home', currency: 'EUR', enabled: true }], []);
    const pdf = await exportMaintenancePdf(client, HOME, '2026-01-01', '2026-03-31');
    expect(client.queries[1]?.values).toEqual([HOME, '2026-01-01', '2026-03-31']);
    expect(client.queries[1]?.text).toContain('l.done_at >= $2::date');
    expect(client.queries[1]?.text).toContain('l.done_at <= $3::date');
    expect(text(pdf)).toContain('2026-01-01 to 2026-03-31');
  });
  it('MAINT-13: no household row is 403 and no log is read', async () => {
    const client = fakeClient([]);
    await expect(exportMaintenancePdf(client, HOME, null, null)).rejects.toMatchObject({ status: 403, code: 'forbidden' });
    expect(client.queries).toHaveLength(1);
  });
  it('MAINT-13: maintenance off is module_disabled and no log is read', async () => {
    const client = fakeClient([{ name: 'Home', currency: 'EUR', enabled: false }]);
    await expect(exportMaintenancePdf(client, HOME, null, null)).rejects.toMatchObject({ status: 403, code: 'module_disabled' });
    expect(client.queries).toHaveLength(1);
  });
});

describe('GET /export/maintenance.pdf', () => {
  const get = (qs: string, auth = true) =>
    new Request(`http://x/export/maintenance.pdf?${qs}`, { headers: auth ? { authorization: 'Bearer t' } : {} });
  beforeEach(() => vi.mocked(withUser).mockReset());

  it('MAINT-13: AC3: no JWT is 401 and never touches the DB', async () => {
    expect((await handler(get(`household_id=${HOME}`, false))).status).toBe(401);
    expect(withUser).not.toHaveBeenCalled();
  });

  it.each([[''], ['household_id=nope'], [`household_id=${HOME}&from=yesterday`], [`household_id=${HOME}&to=2026-02-30`],
    [`household_id=${HOME}&from=2026-05-01&to=2026-04-01`], [`household_id=${HOME}&from=`]])('rejects query "%s" with 400 validation', async (qs) => {
    const res = await handler(get(qs));
    expect(res.status).toBe(400);
    expect(await errCode(res)).toBe('validation');
    expect(withUser).not.toHaveBeenCalled();
  });

  it('MAINT-13: AC1: a valid call is application/pdf with a body', async () => {
    vi.mocked(withUser).mockResolvedValue(buildPdf([{ text: 'x' }]) as never);
    const res = await handler(get(`household_id=${HOME}&from=2026-01-01`));
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('application/pdf');
    expect(res.headers.get('content-disposition')).toContain('attachment');
    const body = Buffer.from(await res.arrayBuffer());
    expect(body.subarray(0, 5).toString()).toBe('%PDF-');
  });

  it('MAINT-13: only GET is allowed', async () => {
    expect((await handler(new Request('http://x/export/maintenance.pdf', { method: 'POST', headers: { authorization: 'Bearer t' } }))).status).toBe(405);
  });
});
