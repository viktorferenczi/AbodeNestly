import type { ListItem } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { taskBadge } from './TaskBadge.ts';

const row = (source: ListItem['source'], maint_task_id: string | null) => ({ id: 'i1', name: 'Filter', source, maint_task_id }) as ListItem;
const titles = new Map([['t1', 'Boiler service']]);

describe('SHOP-17: task badge rules', () => {
  it('AC1: a maintenance-sourced item shows "for: " plus the task title', () => {
    expect(taskBadge(row('maintenance', 't1'), titles)).toBe('for: Boiler service');
  });

  it('AC2: the badge follows the title the map has now', () => {
    expect(taskBadge(row('maintenance', 't1'), new Map([['t1', 'Boiler check']]))).toBe('for: Boiler check');
  });

  it('AC3: a manual item (or any other source) has no badge, even with a task id', () => {
    for (const s of ['manual', 'pantry', 'template', 'recipe'] as const) expect(taskBadge(row(s, 't1'), titles)).toBeUndefined();
  });

  it('a maintenance row with no task id, or a task this device has not pulled, shows no badge', () => {
    expect(taskBadge(row('maintenance', null), titles)).toBeUndefined();
    expect(taskBadge(row('maintenance', 't9'), titles)).toBeUndefined();
  });
});
