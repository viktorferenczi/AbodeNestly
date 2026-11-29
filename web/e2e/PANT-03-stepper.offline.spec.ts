// E2E-PANT-1 (PANT-03 part; the list-line step waits for X1-web) has its online spec in PANT-03-stepper.spec.ts; this file covers the offline path.
import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount, outboxFailedCount } from './helpers/outbox.ts';

// TESTING §6: act offline through the UI, see the row and one outbox entry per write, reconnect, check the push body and an empty outbox.
test.describe('PANT-03: quick plus and minus offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Stepper Offline Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    // The direct inserts bypass create_household, so seed its default locations here.
    const { error: locError } = await admin.from('location').insert([
      { household_id: householdId, name: 'Fridge', kind: 'fridge' },
      { household_id: householdId, name: 'Freezer', kind: 'freezer' },
      { household_id: householdId, name: 'Pantry', kind: 'pantry' },
    ]);
    if (locError) throw locError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('plus and minus offline change the quantity, queue deltas, and the server quantity matches after reconnect', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await expect(page.getByRole('radio', { name: 'Fridge' })).toBeVisible();
    await page.getByRole('button', { name: 'Add item' }).click();
    await page.getByLabel('Name').fill('Milk');
    await page.getByRole('combobox', { name: 'Location' }).selectOption({ label: 'Fridge' });
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('button', { name: /^Milk/ })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('button', { name: 'Adjust quantity of Milk' }).click();
    // A new item starts at 1; the quantity is shown in the stepper's live region, so assert it there.
    const qty = page.locator('[aria-live="polite"]').filter({ hasText: /^\d+$/ });
    await expect(qty).toHaveText('1');
    await page.getByRole('button', { name: 'Add one Milk' }).click();
    await expect(qty).toHaveText('2');
    await page.getByRole('button', { name: 'Add one Milk' }).click();
    await expect(qty).toHaveText('3');
    await page.getByRole('button', { name: 'Use one Milk' }).click();
    await expect(qty).toHaveText('2');
    await expect.poll(() => outboxCount(page, householdId)).toBe(3);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data: Record<string, unknown> }[] }).mutations);
    const deltas = mutations.filter((m) => m.table === 'pantry_item' && m.op === 'delta').map((m) => [m.data.delta, m.data.reason]);
    expect(deltas).toEqual([[1, 'added'], [1, 'added'], [-1, 'used']]);
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
    expect(await outboxFailedCount(page, householdId)).toBe(0);
    await expect
      .poll(async () => {
        const { data } = await adminClient().from('pantry_item').select('quantity').eq('household_id', householdId).eq('name', 'Milk').maybeSingle();
        return Number(data?.quantity);
      })
      .toBe(2);

    // A pull shows the server quantity.
    await page.reload();
    await page.getByRole('button', { name: 'Adjust quantity of Milk' }).click();
    await expect(page.locator('[aria-live="polite"]').filter({ hasText: /^\d+$/ })).toHaveText('2');
  });
});
