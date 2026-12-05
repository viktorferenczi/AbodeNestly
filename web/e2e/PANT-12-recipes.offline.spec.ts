import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount, outboxFailedCount } from './helpers/outbox.ts';

// TESTING §6/§8: the match is computed on the device, so the screens work with the network off; "Add missing to list"
// queues one list_item per missing ingredient and pushes them on reconnect.
test.describe('PANT-12: recipes offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Recipes Offline Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { error: listError } = await admin.from('shopping_list').insert({ household_id: householdId, name: 'Groceries' });
    if (listError) throw listError;
    const { error: itemError } = await admin.from('pantry_item').insert({ household_id: householdId, name: 'Leek', quantity: 3 });
    if (itemError) throw itemError;
    const { data: recipe, error: recipeError } = await admin
      .from('recipe')
      .insert({ household_id: householdId, name: 'Leek soup', instructions: 'Boil the leeks.' })
      .select('id')
      .single();
    if (recipeError) throw recipeError;
    const { error: ingredientError } = await admin.from('recipe_ingredient').insert([
      { household_id: householdId, recipe_id: recipe.id, name: 'Leek', quantity: 2 },
      { household_id: householdId, recipe_id: recipe.id, name: 'Cream', quantity: 1, unit: 'dl' },
    ]);
    if (ingredientError) throw ingredientError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('the list and detail render offline and Add missing is pushed on reconnect', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    // The pantry item and recipes arrive with the first pull; wait for them before going offline.
    await expect(page.getByRole('button', { name: /^Leek/ })).toBeVisible();
    await page.getByRole('link', { name: 'Recipes' }).click();
    await expect(page.getByRole('list', { name: 'Recipes' }).getByText('1 of 2 in stock')).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('radio', { name: 'Can make' }).click();
    await expect(page.getByText('Nothing to cook right now')).toBeVisible();
    await page.getByRole('radio', { name: 'All' }).click();
    await page.getByText('Leek soup').click();
    const ingredients = page.getByRole('list', { name: 'Ingredients' });
    await expect(ingredients.getByText('2 Leek').locator('..')).toContainText('In stock');
    await expect(ingredients.getByText('1 dl Cream').locator('..')).toContainText('Missing');

    await page.getByRole('button', { name: 'Add missing to list' }).click();
    await expect(page.getByText('Added 1 item to Groceries')).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(1);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data?: Record<string, unknown> }[] }).mutations);
    const added = mutations.filter((m) => m.table === 'list_item');
    expect(added).toHaveLength(1);
    expect(added[0]!.data).toMatchObject({ name: 'Cream', source: 'recipe' });
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
    expect(await outboxFailedCount(page, householdId)).toBe(0);
    await expect
      .poll(async () => {
        const { data } = await adminClient().from('list_item').select('name, source').eq('household_id', householdId);
        return data?.map((r) => `${r.name}:${r.source}`);
      })
      .toEqual(['Cream:recipe']);
  });
});
