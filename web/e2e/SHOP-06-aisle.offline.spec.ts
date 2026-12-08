import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// TESTING §6: the last synced order is what an offline device shows, and C5 explains that changing it needs a connection.
test.describe('SHOP-06: aisle order offline', () => {
  let user: E2eUser;
  let householdId: string;
  let storeId: string;
  let listId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Aisle Offline Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: store, error: storeError } = await admin.from('store').insert({ household_id: householdId, name: 'Corner Shop' }).select('id').single();
    if (storeError) throw storeError;
    storeId = store.id as string;
    const { data: list, error: listError } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Weekly', store_id: storeId }).select('id').single();
    if (listError) throw listError;
    listId = list.id as string;
    for (const name of ['Milk', 'Bread', 'Eggs']) {
      const { error: itemError } = await admin.from('list_item').insert({ household_id: householdId, list_id: listId, name });
      if (itemError) throw itemError;
    }
    const { error: orderError } = await admin.from('store_item_order').insert([
      { household_id: householdId, store_id: storeId, name_key: 'eggs', mean_position: 0, samples: 3 },
      { household_id: householdId, store_id: storeId, name_key: 'milk', mean_position: 1, samples: 3 },
    ]);
    if (orderError) throw orderError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('offline the list keeps its order and a C5 drag is refused with a message', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    const rows = page.getByRole('list', { name: 'Items' }).getByRole('button');
    await expect(rows.nth(0)).toContainText('Eggs', { timeout: 15_000 });
    await expect(rows.nth(1)).toContainText('Milk');
    await expect(rows.nth(2)).toContainText('Bread');

    // Offline from here: the list is read from the local database, and the move to C5 is a client-side navigation.
    await context.setOffline(true);
    await expect(rows.nth(0)).toContainText('Eggs');
    await expect(rows.nth(2)).toContainText('Bread');
    await page.evaluate((path) => {
      history.pushState({}, '', path);
      dispatchEvent(new PopStateEvent('popstate'));
    }, `/shopping/stores/${storeId}`);
    await page.getByRole('button', { name: 'Move Eggs down' }).click();
    await expect(page.getByRole('alert')).toContainText("You're offline");
    await expect(page.getByRole('list', { name: 'Aisle order' }).getByRole('listitem').first()).toContainText('Eggs');

    await context.setOffline(false);
  });
});
