import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-SHOP-16: a pantry-sourced item shows the badge and asks "Restock pantry?" on check-off; No writes no pantry movement.
test.describe('SHOP-16: pantry-sourced items', () => {
  let user: E2eUser;
  let householdId: string;
  let listId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Pantry Badge Home', created_by: user.id, module_pantry: true }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: list, error: listError } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Groceries' }).select('id').single();
    if (listError) throw listError;
    listId = list.id as string;
    const { error: itemError } = await admin.from('list_item').insert([
      { household_id: householdId, list_id: listId, name: 'Eggs', source: 'pantry' },
      { household_id: householdId, list_id: listId, name: 'Bread', source: 'manual' },
    ]);
    if (itemError) throw itemError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('badge, Restock pantry? prompt, No writes no movement', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    const items = page.getByRole('list', { name: 'Items' });
    await expect(items.getByText('from pantry')).toHaveCount(1);

    await page.getByRole('checkbox', { name: 'Check off Eggs' }).click();
    await expect(page.getByRole('dialog', { name: 'Restock pantry?' })).toBeVisible();
    await page.getByRole('button', { name: 'No' }).click();
    await expect(page.getByRole('dialog', { name: 'Restock pantry?' })).toHaveCount(0);

    await expect.poll(async () => (await adminClient().from('list_item').select('checked').eq('list_id', listId).eq('name', 'Eggs').single()).data?.checked, { timeout: 15_000 }).toBe(true);
    const { data: movements } = await adminClient().from('pantry_movement').select('id').eq('household_id', householdId);
    expect(movements ?? []).toHaveLength(0);
  });
});
