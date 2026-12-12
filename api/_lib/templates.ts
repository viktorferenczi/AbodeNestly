import type { ApplyTemplateRequest, MaintTask, Season } from '@abodenestly/contract';
import type { Queryable } from './queryable.ts';
import { ApiError } from './errors.ts';

const COLUMNS = `id, household_id, house_id, asset_id, title, description, rrule, next_due, assigned_to, season,
  created_at, updated_at, deleted_at, sync_seq`;

type TaskRow = Omit<MaintTask, 'sync_seq' | 'next_due'> & { sync_seq: string | number; next_due: Date | string | null };

const SEASONS: readonly string[] = ['spring', 'summer', 'autumn', 'winter'];

// next_due is a date column: pg hands it back as a Date at local midnight, so read the local parts, not toISOString.
const isoDate = (d: Date | string | null): string | null => {
  if (d === null || typeof d === 'string') return d;
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
};

export function toMaintTask(r: TaskRow): MaintTask {
  return { ...r, next_due: isoDate(r.next_due), sync_seq: Number(r.sync_seq) };
}

// MAINT-12: one maint_task per live item of the template, in the household the template or the request names.
// The tasks carry the item's title and rrule and the template's season; next_due stays null, so a task is not due
// until a member schedules it (the roll on completion is MAINT-05). Runs inside withUser, so RLS limits every row
// to households the caller belongs to: a template, house or household the caller cannot see is a 404, and nothing
// is inserted before every check has passed.
export async function applyTemplate(client: Queryable, templateId: string, req: ApplyTemplateRequest): Promise<MaintTask[]> {
  const tpl = await client.query(
    'select household_id, season from checklist_template where id = $1 and deleted_at is null',
    [templateId],
  );
  const template = tpl.rows[0] as { household_id: string | null; season: string | null } | undefined;
  if (!template) throw new ApiError(404, 'not_found', 'Template not found');

  let houseHousehold: string | null = null;
  if (req.house_id) {
    const house = await client.query('select household_id from house where id = $1 and deleted_at is null', [req.house_id]);
    houseHousehold = (house.rows[0] as { household_id: string } | undefined)?.household_id ?? null;
    if (!houseHousehold) throw new ApiError(404, 'not_found', 'House not found');
  }

  const targets = [template.household_id, houseHousehold, req.household_id].filter((v): v is string => !!v);
  const householdId = targets[0];
  if (!householdId) throw new ApiError(400, 'validation', 'A global template needs a house_id or a household_id');
  if (targets.some((t) => t !== householdId)) {
    // A household template of another household than the house or the request names: it is not usable there.
    throw new ApiError(404, 'not_found', 'Template not found');
  }

  const household = await client.query('select module_maintenance as enabled from household where id = $1 and deleted_at is null', [householdId]);
  const row = household.rows[0] as { enabled: boolean } | undefined;
  if (!row) throw new ApiError(404, 'not_found', 'Household not found');
  if (!row.enabled) throw new ApiError(403, 'module_disabled', 'The maintenance module is off');

  const season: Season | null = template.season && SEASONS.includes(template.season) ? (template.season as Season) : null;
  const { rows } = await client.query(
    `insert into maint_task (household_id, house_id, title, rrule, season)
     select $1::uuid, $2::uuid, i.title, i.rrule, $3::text
       from checklist_template_item i
      where i.template_id = $4::uuid and i.deleted_at is null
      order by i.created_at, i.id
     returning ${COLUMNS}`,
    [householdId, req.house_id ?? null, season, templateId],
  );
  return rows.map((r) => toMaintTask(r as TaskRow));
}
