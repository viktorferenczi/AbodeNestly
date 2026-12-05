import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-PANT-2: check off a pantry-sourced item, answer Restock pantry? with Yes, and the pantry quantity goes up by the list quantity.
test.describe('PANT-15: restock from a checked-off list item', () => {
  let user: E2eUser;
  let householdId: string;
  let listId: string;
  let pantryId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Restock Home', created_by: user.id, module_pantry: true }).select('id').single();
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

  test('Yes restocks the pantry item by the list quantity', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    await page.getByRole('checkbox', { name: 'Check off Eggs' }).click();
    await expect(page.getByRole('dialog', { name: 'Restock pantry?' })).toBeVisible();
    await page.getByRole('button', { name: 'Yes' }).click();
    await expect
      .poll(async () => (await adminClient().from('pantry_item').select('quantity').eq('id', pantryId).single()).data?.quantity, { timeout: 20_000 })
      .toBe(2);
    const { data: movements } = await adminClient().from('pantry_movement').select('reason, delta').eq('pantry_item_id', pantryId);
    expect(movements).toEqual([expect.objectContaining({ reason: 'restocked', delta: 2 })]);
  });
});
