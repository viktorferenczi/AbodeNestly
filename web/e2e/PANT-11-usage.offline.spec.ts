import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

const daysAgo = (n: number) => new Date(Date.now() - n * 86_400_000).toISOString();

// TESTING §6: the usage screen is computed from local movements, so it renders with the network off.
test.describe('PANT-11: usage offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Usage Offline Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: item, error: itemError } = await admin
      .from('pantry_item')
      .insert({ household_id: householdId, name: 'Oats', unit: 'kg', quantity: 0 })
      .select('id')
      .single();
    if (itemError) throw itemError;
    // Backdated movements cannot come through /sync, which stamps the time itself.
    const { error: moveError } = await admin.from('pantry_movement').insert([
      { household_id: householdId, pantry_item_id: item.id, delta: 5, reason: 'added', created_at: daysAgo(15) },
      { household_id: householdId, pantry_item_id: item.id, delta: -2, reason: 'used', created_at: daysAgo(10) },
      { household_id: householdId, pantry_item_id: item.id, delta: -3, reason: 'used', created_at: daysAgo(2) },
    ]);
    if (moveError) throw moveError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('the rows and eight bars render offline from the pulled movements', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    // The item and its movements arrive with the first pull; wait for them before going offline.
    await expect(page.getByRole('button', { name: /^Oats/ })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Usage' })).toBeVisible();
    await expect.poll(() => page.evaluate(() => navigator.onLine)).toBe(true);

    await context.setOffline(true);
    await page.getByRole('link', { name: 'Usage' }).click();
    const row = page.getByRole('list', { name: 'Usage per item' }).getByRole('listitem').filter({ hasText: 'Oats' });
    await expect(row).toBeVisible();
    await expect(row.getByText(/kg \/ week/)).toBeVisible();
    await expect(row.getByTestId('usage-bar')).toHaveCount(8);
  });
});
