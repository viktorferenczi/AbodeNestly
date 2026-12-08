import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-SHOP-3: assign a store, check items off in the order walked, the server learns it (X4) and the list re-sorts.
test.describe('SHOP-06: aisle order', () => {
  let user: E2eUser;
  let householdId: string;
  let storeId: string;
  let listId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Aisle Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: store, error: storeError } = await admin.from('store').insert({ household_id: householdId, name: 'Lidl' }).select('id').single();
    if (storeError) throw storeError;
    storeId = store.id as string;
    const { data: list, error: listError } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Weekly', store_id: storeId }).select('id').single();
    if (listError) throw listError;
    listId = list.id as string;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  const learned = async () => {
    const { data } = await adminClient().from('store_item_order').select('name_key, mean_position').eq('store_id', storeId);
    return (data ?? []).sort((a, b) => Number(a.mean_position) - Number(b.mean_position)).map((r) => r.name_key as string);
  };

  test('check-off order is learned, and the next list shows it first', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    const bar = page.getByRole('combobox', { name: 'Add an item' });
    for (const name of ['Milk', 'Bread', 'Eggs']) {
      await bar.fill(name);
      await bar.press('Enter');
      await expect(page.getByRole('list', { name: 'Items' }).getByText(name)).toBeVisible();
    }

    // Walked the store as Eggs, Bread, Milk.
    for (const name of ['Eggs', 'Bread', 'Milk']) {
      await page.getByRole('checkbox', { name: `Check off ${name}` }).click();
      await expect(page.getByText(/Checked \(\d\)|All done/)).toBeVisible({ timeout: 10_000 });
    }
    await expect.poll(learned).toEqual(['eggs', 'bread', 'milk']);

    // A new list at the same store, items added in another order, comes out in the learned order.
    const admin = adminClient();
    const { data: next, error } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Next week', store_id: storeId }).select('id').single();
    if (error) throw error;
    for (const name of ['Milk', 'Apples', 'Eggs', 'Bread']) {
      const { error: itemError } = await admin.from('list_item').insert({ household_id: householdId, list_id: next.id, name });
      if (itemError) throw itemError;
    }
    await page.goto(`/shopping/${next.id as string}`);
    const rows = page.getByRole('list', { name: 'Items' }).getByRole('button');
    await expect(rows.nth(0)).toContainText('Eggs', { timeout: 15_000 });
    await expect(rows.nth(1)).toContainText('Bread');
    await expect(rows.nth(2)).toContainText('Milk');
    await expect(rows.nth(3)).toContainText('Apples');

    // C5 shows the learned order, and Reset learning clears it.
    await page.goto(`/shopping/stores/${storeId}`);
    await expect(page.getByRole('list', { name: 'Aisle order' }).getByRole('listitem')).toHaveCount(3);
    await page.getByRole('button', { name: 'Reset learning' }).click();
    await page.getByRole('button', { name: 'Reset' }).click();
    await expect(page.getByText('Nothing learned yet')).toBeVisible();
    await expect.poll(learned).toEqual([]);
  });
});
