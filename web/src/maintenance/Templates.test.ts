import type { MaintTask } from '@abodenestly/contract';
import Dexie from 'dexie';
import { beforeEach, describe, expect, it } from 'vitest';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { openHouseholdDb, type TemplateCacheRow } from '../sync/db.ts';
import { applyChecklist, isApplyDisabled, loadTemplates, parseItems, screenState, sections, taskCountText, validateTemplate } from './Templates.ts';

const tpl = (id: string, name: string, over: Partial<TemplateCacheRow> = {}): TemplateCacheRow => ({ id, household_id: null, name, season: null, items: [], ...over });
const task = { id: 't1', household_id: 'h1', title: 'Clean gutters' } as MaintTask;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
});

describe('MAINT-12: checklist model', () => {
  it('AC4 apply is disabled while offline or while a request runs', () => {
    expect(isApplyDisabled(false, false)).toBe(true);
    expect(isApplyDisabled(true, true)).toBe(true);
    expect(isApplyDisabled(true, false)).toBe(false);
  });

  it('sections splits global from household and orders by season, then name', () => {
    const rows = [tpl('a', 'Zed', { season: 'winter' }), tpl('b', 'Any'), tpl('c', 'Spring jobs', { season: 'spring' }), tpl('d', 'Mine', { household_id: 'h1' })];
    const s = sections(rows);
    expect(s.global.map((r) => r.id)).toEqual(['c', 'a', 'b']);
    expect(s.household.map((r) => r.id)).toEqual(['d']);
  });

  it('screenState is global-only until the household has its own template', () => {
    expect(screenState([tpl('a', 'A')])).toBe('global-only');
    expect(screenState([tpl('a', 'A'), tpl('b', 'B', { household_id: 'h1' })])).toBe('with-custom');
  });

  it('parseItems keeps one trimmed title per non-blank line', () => {
    expect(parseItems(' Clean gutters \n\n  \nCheck roof')).toEqual(['Clean gutters', 'Check roof']);
  });

  it.each([
    [{ name: '', season: '', items: 'a' }, { name: 'empty' }],
    [{ name: 'x', season: '', items: '  \n ' }, { items: 'empty' }],
    [{ name: 'x', season: 'spring', items: 'a' }, {}],
  ] as const)('validateTemplate %j', (form, expected) => {
    expect(validateTemplate({ ...form })).toEqual(expected);
  });

  it('taskCountText pluralises', () => {
    expect(taskCountText(1)).toBe('Added 1 task');
    expect(taskCountText(2)).toBe('Added 2 tasks');
  });

  it('loadTemplates online reads everything and caches only this household', async () => {
    const db = await openHouseholdDb('h1');
    const api = new FakeApiClient();
    api.fetchTemplatesResult = { ok: true, value: [tpl('g', 'Spring'), tpl('m', 'Mine', { household_id: 'h1' })] };
    const loaded = await loadTemplates(db, api, 'h1', true);
    expect(loaded.source).toBe('network');
    expect(loaded.rows).toHaveLength(2);
    expect((await db.template_cache.toArray()).map((r) => r.id)).toEqual(['m']);
    await db.close();
  });

  it('loadTemplates offline answers from the cache, without global templates and without calling the API', async () => {
    const db = await openHouseholdDb('h1');
    await db.template_cache.put(tpl('m', 'Mine', { household_id: 'h1' }));
    const api = new FakeApiClient();
    const loaded = await loadTemplates(db, api, 'h1', false);
    expect(loaded).toMatchObject({ source: 'cache', rows: [{ id: 'm' }] });
    expect(api.fetchTemplatesCalls).toHaveLength(0);
    await db.close();
  });

  it('loadTemplates falls back to the cache when the read fails', async () => {
    const db = await openHouseholdDb('h1');
    await db.template_cache.put(tpl('m', 'Mine', { household_id: 'h1' }));
    const api = new FakeApiClient();
    api.fetchTemplatesResult = { ok: false, error: { code: 'network' } };
    expect((await loadTemplates(db, api, 'h1', true)).rows.map((r) => r.id)).toEqual(['m']);
    await db.close();
  });

  it('applyChecklist stores the created tasks locally and reports them', async () => {
    const db = await openHouseholdDb('h1');
    const api = new FakeApiClient();
    api.applyTemplateResult = { ok: true, value: [task] };
    let applied = 0;
    const out = await applyChecklist({ db, api, online: () => true, onApplied: () => (applied += 1) }, 'g', { household_id: 'h1' });
    expect(out).toEqual({ status: 'applied', tasks: [task] });
    expect(api.applyTemplateCalls).toEqual([{ templateId: 'g', body: { household_id: 'h1' } }]);
    expect((await db.maint_task.toArray()).map((t) => t.id)).toEqual(['t1']);
    expect(applied).toBe(1);
    await db.close();
  });

  it('applyChecklist offline does not call the API', async () => {
    const db = await openHouseholdDb('h1');
    const api = new FakeApiClient();
    expect(await applyChecklist({ db, api, online: () => false }, 'g', { household_id: 'h1' })).toEqual({ status: 'offline' });
    expect(api.applyTemplateCalls).toHaveLength(0);
    await db.close();
  });

  it('applyChecklist maps a refusal to an error and creates nothing', async () => {
    const db = await openHouseholdDb('h1');
    const api = new FakeApiClient();
    api.applyTemplateResult = { ok: false, error: { code: 'not_found' } };
    expect(await applyChecklist({ db, api, online: () => true }, 'g', { household_id: 'h1' })).toEqual({ status: 'error', code: 'not_found' });
    expect(await db.maint_task.count()).toBe(0);
    await db.close();
  });
});
