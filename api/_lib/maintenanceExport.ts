import type { Queryable } from './queryable.ts';
import { ApiError } from './errors.ts';
import { buildPdf, wrap, type PdfLine } from './pdf.ts';

type LogRow = {
  done_at: Date | string;
  task_title: string | null;
  asset_name: string | null;
  contractor_name: string | null;
  cost: string | number | null;
  notes: string | null;
};

// date columns arrive as a Date at local midnight.
const isoDate = (d: Date | string): string => {
  if (typeof d === 'string') return d.slice(0, 10);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
};

// Pure: the rows and the header facts in, the document lines out.
export function exportLines(rows: LogRow[], household: string, currency: string, from: string | null, to: string | null): PdfLine[] {
  const range = from || to ? `${from ?? 'the start'} to ${to ?? 'today'}` : 'all entries';
  const lines: PdfLine[] = [
    { text: 'Maintenance log', title: true },
    { text: `${household} - ${range}`, bold: true },
    { text: `${rows.length} ${rows.length === 1 ? 'entry' : 'entries'}` },
    { text: '' },
  ];
  for (const r of rows) {
    const what = r.task_title ?? r.asset_name ?? 'Job';
    const cost = r.cost === null ? '' : ` - ${Number(r.cost).toFixed(2)} ${currency}`;
    lines.push(...wrap(`${isoDate(r.done_at)} - ${what}${cost}`).map((text, i) => ({ text, bold: i === 0 })));
    const details = [r.task_title && r.asset_name ? `Asset: ${r.asset_name}` : null, r.contractor_name ? `Contractor: ${r.contractor_name}` : null]
      .filter((v): v is string => v !== null)
      .join(' / ');
    if (details) lines.push(...wrap(`    ${details}`, undefined, '        ').map((text) => ({ text })));
    if (r.notes) lines.push(...wrap(`    ${r.notes}`, undefined, '    ').map((text) => ({ text })));
  }
  return lines;
}

// MAINT-13 (SPEC §4, §7): the household's maintenance log as a PDF, oldest first, optionally between two dates
// (inclusive). Soft-deleted logs are left out. Runs inside withUser, so RLS limits every row to households the caller
// belongs to: no household row means "not yours" (or gone), 403.
export async function exportMaintenancePdf(client: Queryable, householdId: string, from: string | null, to: string | null): Promise<Buffer> {
  const household = await client.query(
    'select name, currency, module_maintenance as enabled from household where id = $1 and deleted_at is null',
    [householdId],
  );
  const h = household.rows[0] as { name: string; currency: string; enabled: boolean } | undefined;
  if (!h) throw new ApiError(403, 'forbidden', 'Not a member of this household');
  if (!h.enabled) throw new ApiError(403, 'module_disabled', 'The maintenance module is off');

  const { rows } = await client.query(
    `select l.done_at, t.title as task_title, a.name as asset_name, c.name as contractor_name, l.cost, l.notes
       from maint_log l
       left join maint_task t on t.id = l.task_id
       left join asset a on a.id = l.asset_id
       left join contractor c on c.id = l.contractor_id
      where l.household_id = $1 and l.deleted_at is null
        and ($2::date is null or l.done_at >= $2::date) and ($3::date is null or l.done_at <= $3::date)
      order by l.done_at, l.created_at, l.id`,
    [householdId, from, to],
  );
  return buildPdf(exportLines(rows as LogRow[], h.name, h.currency, from, to));
}
