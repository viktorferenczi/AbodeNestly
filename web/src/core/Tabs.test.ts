import { describe, expect, it } from 'vitest';
import { visibleTabs } from '../app/tabs.ts';
import { startTab } from './auth/landing.ts';

const flags = (module_shopping: boolean, module_pantry: boolean, module_maintenance: boolean) => ({
  id: 'h1',
  module_shopping,
  module_pantry,
  module_maintenance,
});
const keys = (shopping: boolean, pantry: boolean, maintenance: boolean) =>
  visibleTabs({ shopping, pantry, maintenance }).map((t) => t.key);

describe('X7: the tab shell follows the module flags', () => {
  it('X7: AC1: a module whose flag is off has no tab', () => {
    expect(keys(true, false, true)).toEqual(['shopping', 'maintenance', 'home', 'profile']);
    expect(keys(false, true, false)).toEqual(['pantry', 'home', 'profile']);
  });

  it('X7: AC2: the single enabled module is the start tab, and the first enabled one wins otherwise', () => {
    expect(startTab(flags(true, false, false))).toBe('/shopping');
    expect(startTab(flags(false, true, false))).toBe('/pantry');
    expect(startTab(flags(false, false, true))).toBe('/maintenance');
    expect(startTab(flags(false, true, true))).toBe('/pantry');
  });

  it('X7: AC3: with all three modules off the only tabs are Home and Profile, and Home is the start tab', () => {
    expect(keys(false, false, false)).toEqual(['home', 'profile']);
    expect(startTab(flags(false, false, false))).toBe('/home');
  });

  it('X7: with every module on all five tabs show, in design order', () => {
    expect(keys(true, true, true)).toEqual(['shopping', 'pantry', 'maintenance', 'home', 'profile']);
  });
});
