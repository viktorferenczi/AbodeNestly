import type { Household, Location, Profile } from '@abodenestly/contract';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { RequireModule } from '../app/RequireModule.tsx';
import { Shell } from '../app/Shell.tsx';
import { ApiProvider } from '../core/api/ApiProvider.tsx';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { AuthProvider } from '../core/auth/AuthProvider.tsx';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { writeLastHousehold } from '../core/auth/lastHousehold.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { PantryOverview } from './PantryOverview.tsx';
import { PantrySettings } from './PantrySettings.tsx';
import type { Category, PantryItem } from '@abodenestly/contract';

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const defaults = () => [loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer'), loc('p', 'Pantry', 'pantry')];

async function seed(categories: Category[] = defaults10(), items: PantryItem[] = []) {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut(defaults());
  await db.category.bulkPut(categories);
  await db.pantry_item.bulkPut(items);
  await db.close();
}

async function renderAt(path: string, household = house()) {
  const api = new FakeApiClient();
  api.fetchHousehold = async () => ({ ok: true, value: { household, role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household, role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const sync = new FakeSync();
  const wrap = (el: React.ReactNode) => <SyncProvider engine={sync}>{el}</SyncProvider>;
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          { path: '/', element: <p>home</p> },
          {
            element: <RequireModule module="pantry" />,
            children: [
              { path: '/pantry', element: wrap(<PantryOverview />) },
              { path: '/pantry/settings', element: wrap(<PantrySettings />) },
            ],
          },
        ],
      },
    ],
    { initialEntries: [path] },
  );
  render(
    <AuthProvider client={auth}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
  return { sync, router };
}

const item = (id: string, name: string, location_id: string | null, over: Partial<PantryItem> = {}) =>
  ({ id, household_id: 'h1', name, location_id, quantity: 1, unit: null, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null, ...over }) as PantryItem;

async function outbox() {
  const db = await openHouseholdDb('h1');
  const rows = await db.outbox.toArray();
  await db.close();
  return rows.map((r) => r.payload as { table: string; op: string; row_id: string; data?: Record<string, unknown> });
}


beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());


const cat = (id: string, name: string, days: number | null = null, deleted_at: string | null = null) =>
  ({ id, household_id: 'h1', name, default_shelf_days: days, deleted_at }) as Category;
const DEFAULT_ROWS: [string, number | null][] = [
  ['Dairy', 7], ['Meat', 3], ['Fish', 2], ['Fruit & veg', 5], ['Bakery', 4], ['Frozen', 90], ['Dry goods', null], ['Tins & jars', null], ['Drinks', null], ['Other', null],
];
function defaults10() {
  return DEFAULT_ROWS.map(([n, d], i) => cat(`c${i}`, n, d));
}

const FIVE = [cat('k5', 'Leftovers', 5), cat('k0', 'Dry goods', null)];

describe('PANT-08: categories (D4) and suggested expiry (D2)', () => {
  it('D4 defaults-only lists the ten with shelf labels and the caption; custom has none', async () => {
    await seed();
    await renderAt('/pantry/settings');
    const list = await screen.findByRole('list', { name: 'Categories' });
    const buttons = within(list).getAllByRole('button');
    expect(buttons).toHaveLength(10);
    expect(buttons[0]!.textContent).toContain('Bakery');
    expect(buttons[0]!.textContent).toContain('4 days');
    expect(within(list).getByRole('button', { name: /Dry goods/ }).textContent).toContain('No shelf life');
    expect(screen.getByText('Add a category like Leftovers, with how long it usually keeps.')).toBeTruthy();
    cleanup();
    await Dexie.delete('abodenestly-h1');
    await seed([...defaults10(), cat('x', 'Leftovers', 3)]);
    await renderAt('/pantry/settings');
    await screen.findByRole('list', { name: 'Categories' });
    expect(screen.queryByText(/Add a category like/)).toBeNull();
  });

  it('AC3 a category added on D4 is in the D2 picker, and queues one upsert', async () => {
    await seed();
    const { sync, router } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add category' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Leftovers' } });
    fireEvent.change(screen.getByLabelText('Shelf life (days)'), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByRole('button', { name: /^Leftovers/ })).toBeTruthy();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'category', op: 'upsert', data: { name: 'Leftovers', default_shelf_days: 5 } });
    await waitFor(() => expect(sync.kicks).toBe(1));
    await router.navigate('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    const select = await screen.findByRole('combobox', { name: 'Category' });
    expect(within(select).getAllByRole('option').map((o) => o.textContent)).toContain('Leftovers');
    expect(within(select).getAllByRole('option')[0]!.textContent).toBe('No category');
  });

  it('the category sheet validates: blank name, duplicate name and a bad shelf life disable Save with the message', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add category' }));
    const save = screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);
    fireEvent.submit((await screen.findByLabelText('Name')).closest('form')!);
    expect(await screen.findByText('Enter a name')).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: ' dairy ' } });
    expect(await screen.findByText('You already have a category called dairy')).toBeTruthy();
    expect(save.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Leftovers' } });
    expect(save.disabled).toBe(false);
    expect(screen.getByLabelText('Shelf life (days)').getAttribute('inputmode')).toBe('numeric');
    fireEvent.change(screen.getByLabelText('Shelf life (days)'), { target: { value: '0' } });
    expect(screen.getByText('Enter whole days from 1 to 3650, or leave it empty')).toBeTruthy();
    expect(save.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText('Shelf life (days)'), { target: { value: '' } });
    expect(save.disabled).toBe(false);
    expect(await outbox()).toHaveLength(0);
  });

  it('editing queues only the changed column; an unchanged save writes nothing', async () => {
    await seed();
    const { sync } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: /^Dairy/ }));
    expect((screen.getByLabelText('Shelf life (days)') as HTMLInputElement).value).toBe('7');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByLabelText('Name')).toBeNull());
    expect(await outbox()).toHaveLength(0);
    expect(sync.kicks).toBe(0);
    fireEvent.click(screen.getByRole('button', { name: /^Dairy/ }));
    fireEvent.change(await screen.findByLabelText('Shelf life (days)'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    const out = await outbox();
    expect(out[0]).toMatchObject({ table: 'category', row_id: 'c0', data: { default_shelf_days: null } });
    expect(Object.keys(out[0]!.data!)).toEqual(['default_shelf_days']);
  });

  it('Delete category soft-deletes it: the row goes and one delete is queued', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: /^Other/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Delete category' }));
    await waitFor(() => expect(screen.queryByRole('button', { name: /^Other/ })).toBeNull());
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'category', op: 'delete', row_id: 'c9' });
    const db = await openHouseholdDb('h1');
    expect((await db.category.get('c9'))?.deleted_at).not.toBeNull();
    await db.close();
  });

  it('a pull that soft-deletes the open category closes its sheet and queues nothing', async () => {
    await seed();
    await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: /^Dairy/ }));
    await screen.findByRole('heading', { name: 'Edit category' });
    const db = await openHouseholdDb('h1');
    await db.category.update('c0', { deleted_at: '2026-12-01T00:00:00Z' });
    await db.close();
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Edit category' })).toBeNull());
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
    expect(await outbox()).toHaveLength(0);
  });

  it('a selected category missing from the local store reads "This category was deleted" and Suggest stays disabled', async () => {
    await seed(FIVE, [item('i1', 'Butter', 'f', { category_id: 'gone' } as Partial<PantryItem>)]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Butter/ }));
    await screen.findByRole('combobox', { name: 'Category' });
    expect(screen.getByText('This category was deleted')).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Suggest' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.queryByText('Pick a category first')).toBeNull();
  });

  async function openNewItem() {
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    return screen.findByRole('combobox', { name: 'Category' });
  }

  it('AC1 Suggest on a new item with a 5-day category sets Expires to Added + 5 days, and Save queues category_id', async () => {
    await seed(FIVE);
    await renderAt('/pantry');
    const select = await openNewItem();
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Stew' } });
    fireEvent.change(screen.getByLabelText('Added'), { target: { value: '2026-12-01' } });
    fireEvent.change(select, { target: { value: 'k5' } });
    const suggest = screen.getByRole('button', { name: 'Suggest' }) as HTMLButtonElement;
    expect(suggest.disabled).toBe(false);
    fireEvent.click(suggest);
    expect((screen.getByLabelText('Expires') as HTMLInputElement).value).toBe('2026-12-06');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]).toMatchObject({ table: 'pantry_item', op: 'upsert', data: { category_id: 'k5', expires_at: '2026-12-06' } });
  });

  it('AC2 with no category, or one with no shelf life, Suggest is disabled with the hint and the expiry stays', async () => {
    await seed(FIVE);
    await renderAt('/pantry');
    const select = await openNewItem();
    const suggest = screen.getByRole('button', { name: 'Suggest' }) as HTMLButtonElement;
    expect(suggest.disabled).toBe(true);
    expect(suggest.getAttribute('aria-describedby')).toBeTruthy();
    expect(screen.getByText('Pick a category first')).toBeTruthy();
    fireEvent.change(select, { target: { value: 'k0' } });
    expect(suggest.disabled).toBe(true);
    expect(screen.getByText('This category has no shelf life')).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Expires'), { target: { value: '2027-01-05' } });
    fireEvent.click(suggest);
    expect((screen.getByLabelText('Expires') as HTMLInputElement).value).toBe('2027-01-05');
  });

  it('editing: the category is preselected; changing it patches only category_id; a deleted one stays selectable', async () => {
    await seed([...FIVE, cat('kd', 'Old', 2, '2026-11-01T00:00:00Z')], [item('i1', 'Butter', 'f', { category_id: 'kd' } as Partial<PantryItem>), item('i2', 'Jam', 'p', { category_id: 'k5' } as Partial<PantryItem>)]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Butter/ }));
    const select = (await screen.findByRole('combobox', { name: 'Category' })) as HTMLSelectElement;
    expect(select.value).toBe('kd');
    expect(within(select).getAllByRole('option').map((o) => o.textContent)).toContain('Old (deleted)');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Edit item' })).toBeNull());
    expect(await outbox()).toHaveLength(0);
    fireEvent.click(screen.getByRole('button', { name: /^Jam/ }));
    fireEvent.change(await screen.findByRole('combobox', { name: 'Category' }), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]).toMatchObject({ row_id: 'i2', data: { category_id: null } });
    expect(Object.keys((await outbox())[0]!.data!)).toEqual(['category_id']);
  });

  it('AC4 offline (no network at all) adding a category and Suggest both work from local data', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    await seed();
    const { router } = await renderAt('/pantry/settings');
    fireEvent.click(await screen.findByRole('button', { name: 'Add category' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Leftovers' } });
    fireEvent.change(screen.getByLabelText('Shelf life (days)'), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await screen.findByRole('button', { name: /^Leftovers/ });
    await router.navigate('/pantry');
    const select = await openNewItem();
    const leftovers = within(select).getByRole('option', { name: 'Leftovers' }) as HTMLOptionElement;
    fireEvent.change(select, { target: { value: leftovers.value } });
    fireEvent.change(screen.getByLabelText('Added'), { target: { value: '2026-12-01' } });
    fireEvent.click(screen.getByRole('button', { name: 'Suggest' }));
    expect((screen.getByLabelText('Expires') as HTMLInputElement).value).toBe('2026-12-06');
    expect(await outbox()).toHaveLength(1);
    expect(fetchSpy).not.toHaveBeenCalled();
    fetchSpy.mockRestore();
  });
});
