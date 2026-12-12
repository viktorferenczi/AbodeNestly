import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount } from './helpers/outbox.ts';

// TESTING §6: reorder while offline, see the queued writes, reconnect, check the push body, the taught order and an empty outbox.
test.describe('SHOP-07: reorder offline', () => {
  let user: E2eUser;
  let householdId: string;
  let listId: string;
  let storeId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Reorder Offline', created_by: user.id }).select('id').single();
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
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('a move made offline is queued and pushed, and teaches the store, on reconnect', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    const rows = page.getByRole('list', { name: 'Items' }).getByRole('button', { name: /^(Milk|Bread|Eggs)/ });
    await expect(rows.first()).toContainText('Milk', { timeout: 15_000 });

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('button', { name: /^Milk/ }).dispatchEvent('pointerdown');
    await page.getByRole('button', { name: 'Move Milk down' }).click();
    await expect(rows.nth(1)).toContainText('Milk');
    await expect.poll(() => outboxCount(page, householdId)).toBeGreaterThan(0);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data: Record<string, unknown> }[] }).mutations);
    expect(mutations).toContainEqual(expect.objectContaining({ table: 'list_item', op: 'upsert', data: expect.objectContaining({ manual_position: 1 }) }));
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    const { data } = await adminClient().from('store_item_order').select('name_key, mean_position, samples').eq('store_id', storeId);
    expect(data).toContainEqual({ name_key: 'milk', mean_position: 1, samples: 5 });
  });
});
