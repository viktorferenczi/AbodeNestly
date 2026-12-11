import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-CORE-3: the tab bar and the routes follow the household's module flags.
test.describe('E2E-CORE-3: module tabs', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin
      .from('household')
      .insert({ name: 'Tabs Home', created_by: user.id, module_shopping: true, module_pantry: false, module_maintenance: true })
      .select('id')
      .single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('X7: a module that is off has no tab and its route lands on the start tab', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/home');
    const tabs = page.getByRole('navigation');
    await expect(tabs.getByRole('link', { name: 'Shopping' })).toBeVisible();
    await expect(tabs.getByRole('link', { name: 'Maintenance' })).toBeVisible();
    await expect(tabs.getByRole('link', { name: 'Pantry' })).toHaveCount(0);
    await page.goto('/pantry');
    await expect(page).toHaveURL(/\/shopping$/);
  });
});
