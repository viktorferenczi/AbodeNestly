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
import type { PantryItem } from '@abodenestly/contract';

vi.mock('./Items.ts', async (orig) => ({ ...(await orig<typeof import('./Items.ts')>()), UNDO_MS: 150 }));

const house = (over: Partial<Household> = {}) =>
  ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true, ...over }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const defaults = () => [loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer'), loc('p', 'Pantry', 'pantry')];

async function seed(locations: Location[] = defaults(), items: PantryItem[] = []) {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut(locations);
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
  ({ id, household_id: 'h1', name, location_id, category_id: null, quantity: 1, unit: null, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null, ...over }) as PantryItem;
const dateStr = (offset: number) => {
  const d = new Date();
  d.setDate(d.getDate() + offset);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
};

async function outbox() {
  const db = await openHouseholdDb('h1');
  const rows = await db.outbox.toArray();
  await db.close();
  return rows.map((r) => r.payload as { table: string; op: string; row_id: string; data?: Record<string, unknown> });
}

const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));

beforeEach(async () => {
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(() => cleanup());

describe('PANT-02: pantry items (D1, D2)', () => {
  it('AC1 + with a name and location Freezer lists the item under Freezer, and under the Freezer segment', async () => {
    await seed();
    const { router } = await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    expect(screen.getByRole('heading', { name: 'New item' })).toBeTruthy();
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Peas' } });
    fireEvent.change(screen.getByRole('combobox', { name: 'Location' }), { target: { value: 'z' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const freezer = await screen.findByRole('list', { name: 'Freezer' });
    expect(within(freezer).getByRole('button', { name: /^Peas/ })).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: 'Freezer' }));
    await waitFor(() => expect(router.state.location.search).toBe('?location=z'));
    expect(within(screen.getByRole('list', { name: 'Freezer' })).getByRole('button', { name: /^Peas/ })).toBeTruthy();
    const out = await outbox();
    expect(out).toHaveLength(1);
    expect(out[0]).toMatchObject({ table: 'pantry_item', op: 'upsert', data: { name: 'Peas', location_id: 'z' } });
  });

  it('a new item starts in the selected location', async () => {
    await seed();
    await renderAt('/pantry?location=z');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    expect((await screen.findByRole('combobox', { name: 'Location' }) as HTMLSelectElement).value).toBe('z');
  });

  it('PANT-16: ?item=<id> (a tapped eat-soon push) opens that item, then the parameter is dropped', async () => {
    await seed(defaults(), [item('p1', 'Milk', 'f')]);
    const { router } = await renderAt('/pantry?item=p1');
    expect(await screen.findByRole('heading', { name: 'Edit item' })).toBeTruthy();
    expect((screen.getByLabelText('Name') as HTMLInputElement).value).toBe('Milk');
    await waitFor(() => expect(router.state.location.search).toBe(''));
  });

  it('PANT-16: ?item= naming a missing or deleted item just shows the pantry', async () => {
    await seed(defaults(), [item('p1', 'Milk', 'f', { deleted_at: '2026-12-01T00:00:00.000Z' })]);
    const { router } = await renderAt('/pantry?item=p1');
    await screen.findByTestId('pantry');
    expect(screen.queryByRole('heading', { name: 'Edit item' })).toBeNull();
    await waitFor(() => expect(router.state.location.search).toBe(''));
  });

  it('AC2 an expiry shows as the row caption; a past one shows the danger caption and the Expired state on the sheet', async () => {
    await seed();
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Milk' } });
    fireEvent.change(screen.getByLabelText('Expires'), { target: { value: dateStr(30) } });
    expect(screen.queryByText('Expired')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText(/^Expires /)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /^Milk/ }));
    expect(screen.getByRole('heading', { name: 'Edit item' })).toBeTruthy();
    fireEvent.change(await screen.findByLabelText('Expires'), { target: { value: dateStr(-1) } });
    expect(screen.getByText('Expired')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const caption = await screen.findByText(/^Expired /);
    expect(caption.className).toMatch(/danger/);
  });

  it('a soon expiry is worded and warn-coloured', async () => {
    await seed(defaults(), [item('i1', 'Cream', 'f', { expires_at: dateStr(2) })]);
    await renderAt('/pantry');
    const caption = await screen.findByText(/· soon$/);
    expect(caption.className).toMatch(/warn/);
  });

  it('AC3 Delete closes the sheet with an Undo toast; Undo restores the item and writes nothing', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Butter/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Delete' }));
    expect(screen.queryByRole('heading', { name: 'Edit item' })).toBeNull();
    expect(screen.getByText('Deleted Butter')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Butter/ })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Undo' }));
    expect(await screen.findByRole('button', { name: /^Butter/ })).toBeTruthy();
    await wait(300);
    expect(await outbox()).toHaveLength(0);
  });

  it('AC3 letting the toast expire soft-deletes the item: the discarded movement first, then the delete', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Delete Butter' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(2));
    const out = await outbox();
    expect(out[0]).toMatchObject({ table: 'pantry_item', op: 'delta', row_id: 'i1', data: { field: 'quantity', delta: -1, reason: 'discarded' } });
    expect(out[1]).toMatchObject({ table: 'pantry_item', op: 'delete', row_id: 'i1' });
    const db = await openHouseholdDb('h1');
    expect((await db.pantry_item.get('i1'))?.deleted_at).not.toBeNull();
    await db.close();
  });

  it('AC5 the sheet has no quantity input; the quantity shows as text with the unit', async () => {
    await seed(defaults(), [item('i1', 'Flour', 'p', { quantity: 2, unit: 'kg' })]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Flour/ }));
    await screen.findByRole('heading', { name: 'Edit item' });
    expect(screen.queryByRole('spinbutton')).toBeNull();
    expect(within(screen.getByRole('dialog')).queryByLabelText(/quantity/i)).toBeNull();
    expect(screen.getByTestId('quantity').textContent).toBe('2 kg');
  });

  it('editing the expiry queues only expires_at; an unchanged save writes nothing', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    const { sync } = await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Butter/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Edit item' })).toBeNull());
    expect(await outbox()).toHaveLength(0);
    expect(sync.kicks).toBe(0);
    fireEvent.click(screen.getByRole('button', { name: /^Butter/ }));
    fireEvent.change(await screen.findByLabelText('Expires'), { target: { value: '2027-01-05' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    const out = await outbox();
    expect(out[0]).toMatchObject({ row_id: 'i1', data: { expires_at: '2027-01-05' } });
    expect(Object.keys(out[0]!.data!)).toEqual(['expires_at']);
    await waitFor(() => expect(sync.kicks).toBe(1));
  });

  it('the Location options come in D1 order: defaults, then custom places by name', async () => {
    await seed([loc('c2', 'Zeta shelf', 'other'), loc('p', 'Pantry', 'pantry'), loc('c1', 'Attic', 'other'), loc('z', 'Freezer', 'freezer'), loc('f', 'Fridge', 'fridge')]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    const select = await screen.findByRole('combobox', { name: 'Location' });
    expect(within(select).getAllByRole('option').map((o) => o.textContent)).toEqual(['Fridge', 'Freezer', 'Pantry', 'Attic', 'Zeta shelf', 'No location']);
  });

  it('Enter in Name submits the form', async () => {
    await seed();
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    const name = await screen.findByLabelText('Name');
    const form = name.closest('form')!;
    const submitter = form.querySelector('button[type="submit"]') as HTMLButtonElement;
    expect(submitter).toBeTruthy();
    fireEvent.change(name, { target: { value: 'Peas' } });
    fireEvent.click(submitter);
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]).toMatchObject({ op: 'upsert', data: { name: 'Peas', auto_add: true } });
  });

  it('Enter in an empty Name shows "Enter a name"', async () => {
    await seed();
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    const form = (await screen.findByLabelText('Name')).closest('form')!;
    fireEvent.click(form.querySelector('button[type="submit"]')!);
    expect(await screen.findByText('Enter a name')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('a pull while the sheet is open does not make the save revert other columns', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Butter/ }));
    fireEvent.change(await screen.findByLabelText('Expires'), { target: { value: '2027-01-05' } });
    const db = await openHouseholdDb('h1');
    await db.pantry_item.update('i1', { unit: 'kg' });
    await db.close();
    await wait(50);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect(Object.keys((await outbox())[0]!.data!)).toEqual(['expires_at']);
  });

  it('a pull that soft-deletes the row closes the open sheet and queues nothing', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: /^Butter/ }));
    await screen.findByLabelText('Name');
    const db = await openHouseholdDb('h1');
    await db.pantry_item.update('i1', { deleted_at: '2026-11-29T00:00:00Z' });
    await db.close();
    await waitFor(() => expect(screen.queryByLabelText('Name')).toBeNull());
    expect(await outbox()).toHaveLength(0);
  });

  it('Enter on an untouched empty name shows "Enter a name" and writes nothing; Save is disabled', async () => {
    await seed();
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    const name = await screen.findByLabelText('Name');
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.queryByText('Enter a name')).toBeNull();
    fireEvent.submit(name.closest('form')!);
    expect(await screen.findByText('Enter a name')).toBeTruthy();
    expect(await outbox()).toHaveLength(0);
  });

  it('a failed write is shown only inside the sheet and keeps it open', async () => {
    await seed();
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Peas' } });
    const spy = vi.spyOn(Dexie.prototype, 'transaction' as never).mockRejectedValueOnce(new Error('boom') as never);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Could not save the item. Try again.')).toBeTruthy();
    expect(within(screen.getByRole('dialog')).getByText('Could not save the item. Try again.')).toBeTruthy();
    spy.mockRestore();
  });

  it('states: empty, populated with group headings, and filtered-empty for a place with nothing in it', async () => {
    await seed();
    const { router } = await renderAt('/pantry');
    expect(await screen.findByText("Add what's in your fridge")).toBeTruthy();
    cleanup();
    await Dexie.delete('abodenestly-h1');
    await seed(defaults(), [item('i1', 'Butter', 'f'), item('i2', 'Peas', 'z')]);
    const second = await renderAt('/pantry');
    await screen.findByRole('list', { name: 'Fridge' });
    expect(screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['Fridge', 'Freezer']);
    fireEvent.click(screen.getByRole('radio', { name: 'Pantry' }));
    expect(await screen.findByText('Nothing in Pantry yet')).toBeTruthy();
    expect(screen.queryByText("Add what's in your fridge")).toBeNull();
    void router;
    void second;
  });

  it('module off renders nothing', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry', house({ module_pantry: false }));
    await wait(50);
    expect(screen.queryByTestId('pantry')).toBeNull();
  });
});

describe('PANT-04: low-stock threshold and auto-add (D2)', () => {
  const open = async (name: RegExp) => {
    fireEvent.click(await screen.findByRole('button', { name }));
    await screen.findByRole('heading', { name: 'Edit item' });
  };

  it('AC1 stepping + to 1 and saving queues one patch with only low_threshold: 1', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    await open(/^Butter/);
    fireEvent.click(screen.getByRole('button', { name: 'Increase low stock threshold' }));
    expect((screen.getByRole('textbox', { name: 'Low stock threshold' }) as HTMLInputElement).value).toBe('1');
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    const out = await outbox();
    expect(out[0]).toMatchObject({ op: 'upsert', row_id: 'i1', data: { low_threshold: 1 } });
    expect(Object.keys(out[0]!.data!)).toEqual(['low_threshold']);
  });

  it('AC2 turning the switch off and saving patches only auto_add: false', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { low_threshold: 1, auto_add: true })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    const sw = screen.getByRole('switch', { name: 'Add to shopping list automatically' }) as HTMLInputElement;
    expect(sw.checked).toBe(true);
    fireEvent.click(sw);
    expect(sw.checked).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]!.data).toEqual({ auto_add: false });
  });

  it('AC3 with shopping off the switch is hidden, the threshold stays, and a threshold save does not touch auto_add', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { low_threshold: 3, auto_add: false })]);
    await renderAt('/pantry', house({ module_shopping: false }));
    await open(/^Butter/);
    expect(screen.queryByRole('switch')).toBeNull();
    const field = screen.getByRole('textbox', { name: 'Low stock threshold' }) as HTMLInputElement;
    expect(field.value).toBe('3');
    fireEvent.change(field, { target: { value: '4' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]!.data).toEqual({ low_threshold: 4 });
    const db = await openHouseholdDb('h1');
    expect((await db.pantry_item.get('i1'))?.auto_add).toBe(false);
    await db.close();
  });

  it('AC4 offline (no network at all) the threshold change is queued as exactly one outbox row', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    await open(/^Butter/);
    fireEvent.change(screen.getByRole('textbox', { name: 'Low stock threshold' }), { target: { value: '0,5' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]!.data).toEqual({ low_threshold: 0.5 });
    expect(fetchSpy).not.toHaveBeenCalled();
    fetchSpy.mockRestore();
  });

  it('state edit: no banner when above the threshold or with none; an unchanged save writes nothing', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { quantity: 5, low_threshold: 1 })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    expect(screen.queryByText(/^Below threshold/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Edit item' })).toBeNull());
    expect(await outbox()).toHaveLength(0);
  });

  it('state low: the banner names the Groceries list with shopping on and auto-add on', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { quantity: 1, low_threshold: 1, auto_add: true })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    expect(screen.getByRole('status').textContent).toBe('Below threshold — on the Groceries list');
  });

  it('state low: the banner is plain with auto-add off, or with shopping off', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { quantity: 0, low_threshold: 1, auto_add: false })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    expect(screen.getByRole('status').textContent).toBe('Below threshold');
    cleanup();
    await Dexie.delete('abodenestly-h1');
    await seed(defaults(), [item('i1', 'Butter', 'f', { quantity: 0, low_threshold: 1, auto_add: true })]);
    await renderAt('/pantry', house({ module_shopping: false }));
    await open(/^Butter/);
    expect(screen.getByRole('status').textContent).toBe('Below threshold');
  });

  it('the banner follows the stored row, not the unsaved threshold', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { quantity: 1, low_threshold: null })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    fireEvent.change(screen.getByRole('textbox', { name: 'Low stock threshold' }), { target: { value: '5' } });
    expect(screen.queryByText(/^Below threshold/)).toBeNull();
  });

  it('interactions: an invalid threshold shows the inline error and disables Save; clearing means no threshold (null)', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { low_threshold: 2 })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    const field = screen.getByRole('textbox', { name: 'Low stock threshold' });
    fireEvent.change(field, { target: { value: 'abc' } });
    expect(screen.getByRole('alert').textContent).toBe('Enter a number, or leave it empty');
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(field, { target: { value: '' } });
    expect(screen.queryByRole('alert')).toBeNull();
    const hint = screen.getByText('Set a threshold to use this');
    expect(screen.getByRole('switch', { name: 'Add to shopping list automatically' }).getAttribute('aria-describedby')).toBe(hint.id);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(async () => expect(await outbox()).toHaveLength(1));
    expect((await outbox())[0]!.data).toEqual({ low_threshold: null });
  });

  it('stepper: + from empty gives 1, − from 1 gives 0 and − from 0 clears it', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f')]);
    await renderAt('/pantry');
    await open(/^Butter/);
    const field = screen.getByRole('textbox', { name: 'Low stock threshold' }) as HTMLInputElement;
    const stepper = field.parentElement!;
    fireEvent.click(within(stepper).getByRole('button', { name: 'Increase low stock threshold' }));
    expect(field.value).toBe('1');
    fireEvent.click(within(stepper).getByRole('button', { name: 'Decrease low stock threshold' }));
    expect(field.value).toBe('0');
    fireEvent.click(within(stepper).getByRole('button', { name: 'Decrease low stock threshold' }));
    expect(field.value).toBe('');
  });

  it('stepper: from a stored threshold of 0, + gives 1, − goes back to 0 and a second − clears', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { low_threshold: 0 })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    const field = screen.getByRole('textbox', { name: 'Low stock threshold' }) as HTMLInputElement;
    expect(field.value).toBe('0');
    const stepper = field.parentElement!;
    fireEvent.click(within(stepper).getByRole('button', { name: 'Increase low stock threshold' }));
    expect(field.value).toBe('1');
    fireEvent.click(within(stepper).getByRole('button', { name: 'Decrease low stock threshold' }));
    expect(field.value).toBe('0');
    fireEvent.click(within(stepper).getByRole('button', { name: 'Decrease low stock threshold' }));
    expect(field.value).toBe('');
  });

  it('the hint is not tied to the switch once a threshold is set', async () => {
    await seed(defaults(), [item('i1', 'Butter', 'f', { low_threshold: 2 })]);
    await renderAt('/pantry');
    await open(/^Butter/);
    expect(screen.getByRole('switch', { name: 'Add to shopping list automatically' }).getAttribute('aria-describedby')).toBeNull();
  });
});

describe('PANT-03: quick plus and minus (D1)', () => {
  const swipeRight = (el: HTMLElement) => {
    fireEvent.pointerDown(el, { clientX: 100 });
    fireEvent.pointerMove(el, { clientX: 220 });
    fireEvent.pointerUp(el, { clientX: 220 });
  };
  const rowOf = async (name: string) => (await screen.findByRole('button', { name: new RegExp(`^${name}`) })).parentElement!;

  it('AC1 a swipe right shows Use one, the quantity and Add one; so does the Adjust button', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { quantity: 2, unit: 'l' }), item('i2', 'Eggs', 'f', { quantity: 6 })]);
    await renderAt('/pantry');
    expect(screen.queryByRole('button', { name: 'Use one Milk' })).toBeNull();
    swipeRight(await rowOf('Milk'));
    expect(await screen.findByRole('button', { name: 'Use one Milk' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Add one Milk' })).toBeTruthy();
    expect(screen.getByText('2 l').getAttribute('aria-live')).toBe('polite');
    // Another row opening closes this one.
    fireEvent.click(screen.getByRole('button', { name: 'Adjust quantity of Eggs' }));
    expect(screen.getByRole('button', { name: 'Adjust quantity of Eggs' }).getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByRole('button', { name: 'Use one Eggs' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Use one Milk' })).toBeNull();
  });

  it('Escape closes the open stepper, and a second swipe right closes it too', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f')]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Adjust quantity of Milk' }));
    expect(screen.getByRole('button', { name: 'Use one Milk' })).toBeTruthy();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('button', { name: 'Use one Milk' })).toBeNull();
    swipeRight(await rowOf('Milk'));
    expect(await screen.findByRole('button', { name: 'Use one Milk' })).toBeTruthy();
    swipeRight(await rowOf('Milk'));
    expect(screen.queryByRole('button', { name: 'Use one Milk' })).toBeNull();
  });

  it('AC2 and AC3 minus queues -1 used and plus +1 added, and the shown quantity follows', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { quantity: 3 })]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Adjust quantity of Milk' }));
    fireEvent.click(screen.getByRole('button', { name: 'Use one Milk' }));
    await waitFor(() => expect(screen.getByText('2')).toBeTruthy());
    fireEvent.click(screen.getByRole('button', { name: 'Add one Milk' }));
    await waitFor(() => expect(screen.getByText('3')).toBeTruthy());
    const out = await outbox();
    expect(out.map((o) => [o.op, o.data])).toEqual([
      ['delta', { field: 'quantity', delta: -1, reason: 'used' }],
      ['delta', { field: 'quantity', delta: 1, reason: 'added' }],
    ]);
  });

  it('AC4 offline (no network at all) both buttons change the quantity and queue a delta each, without a quantity key', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    await seed(defaults(), [item('i1', 'Milk', 'f', { quantity: 1 })]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Adjust quantity of Milk' }));
    fireEvent.click(screen.getByRole('button', { name: 'Use one Milk' }));
    await waitFor(() => expect(screen.getByText('0')).toBeTruthy());
    fireEvent.click(screen.getByRole('button', { name: 'Add one Milk' }));
    await waitFor(() => expect(screen.getByText('1')).toBeTruthy());
    const out = await outbox();
    expect(out).toHaveLength(2);
    expect(out.every((o) => o.op === 'delta' && !('quantity' in o.data!))).toBe(true);
    expect(fetchSpy).not.toHaveBeenCalled();
    fetchSpy.mockRestore();
  });

  it('minus is disabled at 0, and a negative server quantity shows as 0', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f', { quantity: -2 })]);
    await renderAt('/pantry');
    fireEvent.click(await screen.findByRole('button', { name: 'Adjust quantity of Milk' }));
    expect((screen.getByRole('button', { name: 'Use one Milk' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText('0')).toBeTruthy();
  });

  it('swipe left still deletes with the undo toast', async () => {
    await seed(defaults(), [item('i1', 'Milk', 'f')]);
    await renderAt('/pantry');
    const row = await rowOf('Milk');
    fireEvent.pointerDown(row, { clientX: 220 });
    fireEvent.pointerMove(row, { clientX: 100 });
    fireEvent.pointerUp(row, { clientX: 100 });
    expect(await screen.findByText('Deleted Milk')).toBeTruthy();
  });
});
