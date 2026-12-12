import type { ApplyTemplateRequest, MaintTask, Season } from '@abodenestly/contract';
import type { ApiClient, ApiFailure } from '../core/api/apiClient.ts';
import type { HouseholdDb, TemplateCacheRow } from '../sync/db.ts';

export const SEASONS: readonly Season[] = ['spring', 'summer', 'autumn', 'winter'];

const SEASON_RANK = new Map<string | null, number>([...SEASONS.map((s, i): [string, number] => [s, i]), [null, SEASONS.length]]);

/** Spring first, then summer, autumn, winter, then the ones with no season; by name inside a season. */
const bySeasonThenName = (a: TemplateCacheRow, b: TemplateCacheRow) =>
  (SEASON_RANK.get(a.season) ?? SEASONS.length) - (SEASON_RANK.get(b.season) ?? SEASONS.length) ||
  a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }) ||
  a.id.localeCompare(b.id);

/** DESIGN E14 sections: global templates (household_id null) and this household's. */
export function sections(rows: TemplateCacheRow[]): { global: TemplateCacheRow[]; household: TemplateCacheRow[] } {
  return {
    global: rows.filter((r) => r.household_id == null).sort(bySeasonThenName),
    household: rows.filter((r) => r.household_id != null).sort(bySeasonThenName),
  };
}

/** DESIGN E14 states: `global-only` until the household has a template of its own. */
export const screenState = (rows: TemplateCacheRow[]): 'global-only' | 'with-custom' => (rows.some((r) => r.household_id != null) ? 'with-custom' : 'global-only');

/** AC4: applying needs the API, so Apply is off while offline (global templates are not even listed then) and while a request runs. */
export const isApplyDisabled = (online: boolean, applying: boolean): boolean => applying || !online;

export type Loaded = { rows: TemplateCacheRow[]; source: 'network' | 'cache' };

/**
 * Reads the templates online and refreshes this household's cache; offline (or when the read fails) only the cached household
 * templates are shown. Global templates are never cached (MAINT-12-db default: they are not in the sync list).
 */
export async function loadTemplates(db: HouseholdDb, api: Pick<ApiClient, 'fetchTemplates'>, householdId: string, online: boolean): Promise<Loaded> {
  if (online) {
    const res = await api.fetchTemplates(householdId);
    if (res.ok) {
      const own = res.value.filter((r) => r.household_id === householdId);
      await db.transaction('rw', db.template_cache, async () => {
        await db.template_cache.clear();
        await db.template_cache.bulkPut(own);
      });
      return { rows: res.value, source: 'network' };
    }
  }
  return { rows: await db.template_cache.where('household_id').equals(householdId).toArray(), source: 'cache' };
}

/** One title per line; blank lines and surrounding spaces are dropped. */
export const parseItems = (text: string): string[] =>
  text
    .split('\n')
    .map((l) => l.trim())
    .filter(Boolean);

export type TemplateForm = { name: string; season: Season | ''; items: string };
export const emptyTemplateForm: TemplateForm = { name: '', season: '', items: '' };

/** MAINT-12-db: the name is required; a checklist with no items would apply to nothing. */
export function validateTemplate(f: TemplateForm): { name?: 'empty'; items?: 'empty' } {
  const out: { name?: 'empty'; items?: 'empty' } = {};
  if (!f.name.trim()) out.name = 'empty';
  if (parseItems(f.items).length === 0) out.items = 'empty';
  return out;
}

export type ApplyOutcome = { status: 'applied'; tasks: MaintTask[] } | { status: 'offline' } | { status: 'error'; code: ApiFailure['code'] };

export type ApplyDeps = { db: HouseholdDb; api: Pick<ApiClient, 'applyTemplate'>; online: () => boolean; onApplied?: () => void };

/**
 * AC3: POST the apply, then put the created tasks into the local table so Tasks shows them at once (the next pull replaces
 * them with the server rows). Needs the network: offline it does not even try.
 */
export async function applyChecklist(deps: ApplyDeps, templateId: string, body: ApplyTemplateRequest): Promise<ApplyOutcome> {
  if (!deps.online()) return { status: 'offline' };
  const res = await deps.api.applyTemplate(templateId, body);
  if (!res.ok) return res.error.code === 'network' ? { status: 'offline' } : { status: 'error', code: res.error.code };
  await deps.db.maint_task.bulkPut(res.value);
  deps.onApplied?.();
  return { status: 'applied', tasks: res.value };
}

export const taskCountText = (n: number) => `Added ${n} ${n === 1 ? 'task' : 'tasks'}`;
