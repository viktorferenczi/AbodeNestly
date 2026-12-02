import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';
import { outboxCount } from './helpers/outbox.ts';

const CODE = '3017620422003';

// TESTING §6. Headless Chromium has BarcodeDetector but no camera, so getUserMedia fails and the scanner shows its manual code field.
test.describe('PANT-09: barcode scan for a pantry item, offline', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Pantry Barcode Offline', created_by: user.id }).select('id').single();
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
    // The API writes this row when a lookup succeeds; the later rename pushes barcode, which has a foreign key to it.
    const { error: productError } = await admin.from('product').upsert({ barcode: CODE, name: 'Nutella', brand: 'Ferrero', source: 'openfoodfacts' });
    if (productError) throw productError;
  });

  test.afterAll(async () => {
    const admin = adminClient();
    await admin.from('household').delete().eq('id', householdId);
    await admin.from('product').delete().eq('barcode', CODE);
    await deleteUser(user);
  });

  test('a code entered offline is added by its number and renamed once the lookup works', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await expect(page.getByRole('radio', { name: 'Fridge' })).toBeVisible();

    const pushes: string[] = [];
    await page.route('**/sync', (route) => {
      if (route.request().method() === 'POST') pushes.push(route.request().postData() ?? '');
      return route.continue();
    });

    await context.setOffline(true);
    await page.getByRole('button', { name: 'Scan barcode' }).click();
    await page.getByLabel('Barcode').fill(CODE);
    await page.getByRole('button', { name: 'Look up' }).click();
    await expect(page.getByText(`Added ${CODE}. We'll look it up when you're back online`)).toBeVisible();
    await page.getByRole('button', { name: 'Done' }).click();
    await expect(page.getByRole('button', { name: new RegExp(`^${CODE}`) })).toBeVisible();
    await expect.poll(() => outboxCount(page, householdId)).toBe(1);

    // The lookup answers with the product once the network is back.
    await page.route('**/products/*', (route) =>
      route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ barcode: CODE, name: 'Nutella', brand: 'Ferrero', category: null, image_url: null, default_unit: null }),
      }),
    );
    await context.setOffline(false);
    await expect(page.getByRole('button', { name: /^Nutella/ })).toBeVisible();
    await expect
      .poll(() =>
        pushes
          .flatMap((p) => (JSON.parse(p) as { mutations: { table: string; op: string; data: { name?: string; barcode?: string } }[] }).mutations)
          .some((m) => m.table === 'pantry_item' && m.op === 'upsert' && m.data.name === 'Nutella' && m.data.barcode === CODE),
      )
      .toBe(true);
    await expect.poll(() => outboxCount(page, householdId)).toBe(0);
  });
});
