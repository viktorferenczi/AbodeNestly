import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// X2 / E2E-PANT-2 (gate): with the pantry module off, a pantry-sourced line still in the household checks off with no
// "Restock pantry?" prompt and no pantry movement is written.
test.describe('X2: restock only when pantry is on', () => {
  let user: E2eUser;
  let householdId: string;
  let listId: string;
  let pantryId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Gate Home', created_by: user.id, module_pantry: false }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: list, error: listError } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Groceries' }).select('id').single();
    if (listError) throw listError;
    listId = list.id as string;
    const { data: pantry, error: pantryError } = await admin.from('pantry_item').insert({ household_id: householdId, name: 'Eggs' }).select('id').single();
    if (pantryError) throw pantryError;
    pantryId = pantry.id as string;
    const { error: itemError } = await admin
      .from('list_item')
      .insert({ household_id: householdId, list_id: listId, name: 'Eggs', quantity: 2, source: 'pantry', pantry_item_id: pantryId });
    if (itemError) throw itemError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('pantry off: no prompt and no movement', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    await page.getByRole('checkbox', { name: 'Check off Eggs' }).click();
    await expect(page.getByRole('dialog', { name: 'Restock pantry?' })).toHaveCount(0);
    await expect(page.getByRole('checkbox', { name: 'Uncheck Eggs' })).toBeVisible();
    const { data: movements } = await adminClient().from('pantry_movement').select('id').eq('pantry_item_id', pantryId);
    expect(movements).toEqual([]);
  });
});
