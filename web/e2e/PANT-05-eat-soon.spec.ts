import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount } from './helpers/outbox.ts';

const inDays = (n: number) => {
  const d = new Date();
  d.setDate(d.getDate() + n);
  const p = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
};

// E2E-PANT-3 (TESTING §8): an item expiring in 2 days shows under This week on Eat soon.
test.describe('PANT-05: eat soon online', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Eat Soon Online Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    // The direct inserts bypass create_household, so seed a default location here.
    const { error: locError } = await admin.from('location').insert([{ household_id: householdId, name: 'Fridge', kind: 'fridge' }]);
    if (locError) throw locError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('E2E-PANT-3: eat-soon shows an item expiring in 2 days under This week, and Used removes it', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await expect(page.getByRole('radio', { name: 'Fridge' })).toBeVisible();
    await page.getByRole('button', { name: 'Add item' }).click();
    await page.getByLabel('Name').fill('Yogurt');
    await page.getByRole('combobox', { name: 'Location' }).selectOption({ label: 'Fridge' });
    await page.getByLabel('Expires').fill(inDays(2));
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('button', { name: /^Yogurt/ })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
    await page.getByRole('link', { name: 'Eat soon' }).click();
    await expect(page.getByRole('heading', { name: 'Eat soon' })).toBeVisible();
    await expect(page.getByRole('heading', { name: 'This week' })).toBeVisible();
    await expect(page.getByRole('list', { name: 'This week' }).getByRole('button', { name: /^Yogurt/ })).toBeVisible();

    await page.getByRole('button', { name: 'Used Yogurt' }).click();
    await expect(page.getByText('Used Yogurt')).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId), { timeout: 15_000 }).toBe(0);
    await expect
      .poll(async () => {
        const { data } = await adminClient().from('pantry_item').select('deleted_at').eq('household_id', householdId).eq('name', 'Yogurt').maybeSingle();
        return data?.deleted_at != null;
      })
      .toBe(true);
    await expect(page.getByText('Nothing expiring this week')).toBeVisible();
  });
});
