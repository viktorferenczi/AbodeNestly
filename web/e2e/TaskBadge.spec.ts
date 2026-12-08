import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-MAINT-2 (SHOP-17 part): a line sent from a maintenance task says which job it is for; a manual line has no badge; a rename shows after the next pull.
test.describe('SHOP-17: maintenance consumables on the list', () => {
  let user: E2eUser;
  let householdId: string;
  let listId: string;
  let taskId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Task Badge Home', created_by: user.id, module_maintenance: true }).select('id').single();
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

  test('the badge names the task, a rename shows on reload, manual rows have none', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto(`/shopping/${listId}`);
    const items = page.getByRole('list', { name: 'Items' });
    await expect(items.getByText('for: Boiler service')).toHaveCount(1);
    await expect(items.getByText(/^for: /)).toHaveCount(1);

    const { error } = await adminClient().from('maint_task').update({ title: 'Boiler check' }).eq('id', taskId);
    if (error) throw error;
    await expect(async () => {
      await page.reload();
      await expect(items.getByText('for: Boiler check')).toBeVisible({ timeout: 2_000 });
    }).toPass({ timeout: 30_000 });
    await expect(items.getByText('for: Boiler service')).toHaveCount(0);
  });
});
