import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// TESTING §6: the "for: …" badge comes from local rows, so it still renders with no connection.
test.describe('SHOP-17: task badge offline', () => {
  let user: E2eUser;
  let householdId: string;
  let listId: string;
  let taskId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Task Badge Offline', created_by: user.id, module_maintenance: true }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: task, error: taskError } = await admin.from('maint_task').insert({ household_id: householdId, title: 'Boiler service' }).select('id').single();
    if (taskError) throw taskError;
    taskId = task.id as string;
    const { data: list, error: listError } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Groceries' }).select('id').single();
    if (listError) throw listError;
    listId = list.id as string;
    const { error: itemError } = await admin.from('list_item').insert([
      { household_id: householdId, list_id: listId, name: 'Filter', source: 'maintenance', maint_task_id: taskId },
      { household_id: householdId, list_id: listId, name: 'Bread', source: 'manual' },
    ]);
    if (itemError) throw itemError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('the badge shows after going offline and reloading', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    await expect(page.getByRole('list', { name: 'Items' }).getByText('for: Boiler service')).toBeVisible();
    await context.setOffline(true);
    await page.reload().catch(() => undefined);
    await expect(page.getByRole('list', { name: 'Items' }).getByText('for: Boiler service')).toBeVisible();
  });
});
