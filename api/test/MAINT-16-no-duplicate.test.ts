import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { routes } from '@abodenestly/contract';

const PATH = '/tasks/{id}/consumables-to-list';

// Every file under api/ that is a deployable route (not _lib, not tests).
function routeFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    if (name.startsWith('_') || name === 'test' || name === 'node_modules' || name === 'scripts') return [];
    const full = join(dir, name);
    return statSync(full).isDirectory() ? routeFiles(full) : full.endsWith('.ts') ? [full] : [];
  });
}

describe('MAINT-16: sending consumables is X3, not a second route', () => {
  it('AC1: the route table lists consumables-to-list exactly once', () => {
    expect(routes.filter((r) => r.path === PATH)).toHaveLength(1);
    expect(routes.filter((r) => r.path.endsWith('/consumables-to-list'))).toHaveLength(1);
  });

  it('AC1: exactly one deployable function serves consumables-to-list', () => {
    const root = fileURLToPath(new URL('..', import.meta.url));
    const serving = routeFiles(root).filter((f) => /consumables-to-list/.test(f) || readFileSync(f, 'utf8').includes('sendConsumablesToList('));
    expect(serving.map((f) => f.slice(root.length))).toEqual([join('tasks', '[id]', 'consumables-to-list.ts')]);
  });
});
