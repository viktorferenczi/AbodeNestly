import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount } from './helpers/outbox.ts';

// E2E-PANT-1 (PANT-03 part; the list-line step waits for X1-web): add an item, open the stepper, plus then minus,
// and the server quantity matches after sync.
test.describe('PANT-03: quick plus and minus online', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Stepper Online Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { error: locError } = await admin.from('location').insert([{ household_id: householdId, name: 'Fridge', kind: 'fridge' }]);
    if (locError) throw locError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('E2E-PANT-1 (PANT-03 part; the list-line step waits for X1-web): plus and minus sync and the server quantity matches', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await expect(page.getByRole('radio', { name: 'Fridge' })).toBeVisible();
    await page.getByRole('button', { name: 'Add item' }).click();
    await page.getByLabel('Name').fill('Eggs');
    await page.getByRole('combobox', { name: 'Location' }).selectOption({ label: 'Fridge' });
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('button', { name: /^Eggs/ })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    await page.getByRole('button', { name: 'Adjust quantity of Eggs' }).click();
    const qty = page.locator('[aria-live="polite"]').filter({ hasText: /^\d+$/ });
    await expect(qty).toHaveText('1');
    await page.getByRole('button', { name: 'Add one Eggs' }).click();
    await expect(qty).toHaveText('2');
    await page.getByRole('button', { name: 'Add one Eggs' }).click();
    await expect(qty).toHaveText('3');
    await page.getByRole('button', { name: 'Use one Eggs' }).click();
    await expect(qty).toHaveText('2');

    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
    await expect
      .poll(async () => {
        const { data } = await adminClient().from('pantry_item').select('quantity').eq('household_id', householdId).eq('name', 'Eggs').maybeSingle();
        return Number(data?.quantity);
      })
      .toBe(2);

    // A pull shows the same quantity.
    await page.reload();
    await page.getByRole('button', { name: 'Adjust quantity of Eggs' }).click();
    await expect(page.locator('[aria-live="polite"]').filter({ hasText: /^\d+$/ })).toHaveText('2');
  });
});
