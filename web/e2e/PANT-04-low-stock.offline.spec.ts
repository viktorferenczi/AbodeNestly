import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount, outboxFailedCount } from './helpers/outbox.ts';

// TESTING §6: act offline through the UI, see the row and one outbox entry per write, reconnect, check the push body and an empty outbox.
test.describe('PANT-04: low-stock threshold offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Low Stock Offline Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    // The direct inserts bypass create_household, so seed its default locations here.
    const { error: locError } = await admin.from('location').insert([
      { household_id: householdId, name: 'Fridge', kind: 'fridge' },
      { household_id: householdId, name: 'Freezer', kind: 'freezer' },
      { household_id: householdId, name: 'Pantry', kind: 'pantry' },
    ]);
    if (locError) throw locError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('a threshold set offline is queued and pushed on reconnect without quantity', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await expect(page.getByRole('radio', { name: 'Fridge' })).toBeVisible();
    await page.getByRole('button', { name: 'Add item' }).click();
    await page.getByLabel('Name').fill('Butter');
    await page.getByRole('combobox', { name: 'Location' }).selectOption({ label: 'Fridge' });
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('button', { name: /^Butter/ })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('button', { name: /^Butter/ }).click();
    await page.getByRole('button', { name: 'Increase low stock threshold' }).click();
    await expect(page.getByRole('textbox', { name: 'Low stock threshold' })).toHaveValue('1');
    await page.getByRole('switch', { name: 'Add to shopping list automatically' }).uncheck();
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('dialog')).toBeHidden();
    await expect.poll(() => outboxCount(page, householdId)).toBe(1);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data: Record<string, unknown> }[] }).mutations);
    const items = mutations.filter((m) => m.table === 'pantry_item');
    expect(items).toContainEqual(expect.objectContaining({ op: 'upsert', data: { low_threshold: 1, auto_add: false } }));
    expect(items.every((m) => !('quantity' in (m.data ?? {})))).toBe(true);
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
    // A rejected patch moves to outbox_failed instead of staying queued, so an empty outbox alone proves nothing.
    expect(await outboxFailedCount(page, householdId)).toBe(0);
    await expect
      .poll(async () => {
        const { data } = await adminClient().from('pantry_item').select('low_threshold, auto_add').eq('household_id', householdId).eq('name', 'Butter').maybeSingle();
        return data;
      })
      .toEqual({ low_threshold: 1, auto_add: false });
  });
});
