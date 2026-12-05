import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount } from './helpers/outbox.ts';

// TESTING §6: act offline through the UI, see the row and one outbox entry per write, reconnect, check the push body and an empty outbox.
test.describe('PANT-12: recipes offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Recipes Offline Home', created_by: user.id, module_pantry: true }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { error: itemError } = await admin.from('pantry_item').insert({ household_id: householdId, name: 'Salt' });
    if (itemError) throw itemError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('a recipe added offline is listed at once and pushed on reconnect', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry/recipes');
    await expect(page.getByRole('radio', { name: 'Can make' })).toBeVisible();

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('button', { name: 'Add recipe' }).click();
    await page.getByLabel('Name').fill('Salted nothing');
    await page.getByLabel('Ingredients').fill('salt');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByText('Salted nothing')).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(2);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string }[] }).mutations);
    expect(mutations.map((m) => m.table)).toEqual(expect.arrayContaining(['recipe', 'recipe_ingredient']));
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    await expect.poll(async () => (await adminClient().from('recipe').select('name').eq('household_id', householdId)).data?.length).toBe(1);
  });
});
