import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount } from './helpers/outbox.ts';

// TESTING §6: act offline through the UI, see the row and one outbox entry, reconnect, check the push body and an empty outbox.
test.describe('PANT-01: locations offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Locations Offline Home', created_by: user.id }).select('id').single();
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

  test('a location added offline shows at once and is pushed on reconnect', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry/settings');
    await expect(page.getByRole('heading', { name: 'Pantry settings' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Fridge' })).toBeVisible();

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('button', { name: 'Add location' }).click();
    await page.getByLabel('Name').fill('Garage shelf');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('button', { name: /^Garage shelf/ })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(1);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data: { name?: string } }[] }).mutations);
    expect(mutations).toContainEqual(expect.objectContaining({ table: 'location', op: 'upsert', data: expect.objectContaining({ name: 'Garage shelf' }) }));
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
  });
});
