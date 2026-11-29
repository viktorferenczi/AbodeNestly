import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount, outboxFailedCount } from './helpers/outbox.ts';

const inDays = (n: number) => {
  const d = new Date();
  d.setDate(d.getDate() + n);
  const p = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
};

// TESTING §6: act offline through the UI, see the row and one outbox entry per write, reconnect, check the push body and an empty outbox.
test.describe('PANT-05: eat soon offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Eat Soon Offline Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    // The direct inserts bypass create_household, so seed a default location here.
    const { error: locError } = await admin.from('location').insert([{ household_id: householdId, name: 'Fridge', kind: 'fridge' }]);
    if (locError) throw locError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('the groups render offline, Used queues a movement and the delete, and both are pushed on reconnect', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await expect(page.getByRole('radio', { name: 'Fridge' })).toBeVisible();
    await page.getByRole('button', { name: 'Add item' }).click();
    await page.getByLabel('Name').fill('Yogurt');
    await page.getByRole('combobox', { name: 'Location' }).selectOption({ label: 'Fridge' });
    await page.getByLabel('Expires').fill(inDays(2));
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('button', { name: /^Yogurt/ })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('link', { name: 'Eat soon' }).click();
    await expect(page.getByRole('list', { name: 'This week' }).getByRole('button', { name: /^Yogurt/ })).toBeVisible();
    await page.getByRole('button', { name: 'Used Yogurt' }).click();
    await expect(page.getByText('Used Yogurt')).toBeVisible();
    // The write happens when the 5 s undo window ends: a used movement, then the delete.
    await expect.poll(() => outboxCount(page, householdId), { timeout: 15_000 }).toBe(2);

    await context.setOffline(false);
    await expect.poll(() => pushes.length).toBeGreaterThan(0);
    const mutations = pushes.flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data?: Record<string, unknown> }[] }).mutations);
    const pantry = mutations.filter((m) => m.table === 'pantry_item');
    expect(pantry.map((m) => m.op)).toEqual(['delta', 'delete']);
    expect(pantry[0]!.data).toMatchObject({ delta: -1, reason: 'used' });
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
    expect(await outboxFailedCount(page, householdId)).toBe(0);
    await expect
      .poll(async () => {
        const { data } = await adminClient().from('pantry_item').select('deleted_at').eq('household_id', householdId).eq('name', 'Yogurt').maybeSingle();
        return data?.deleted_at != null;
      })
      .toBe(true);
  });
});
