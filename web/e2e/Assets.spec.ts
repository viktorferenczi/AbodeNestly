import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-MAINT-1 (assets part): add an asset with its warranty, reopen it, and edit the serial.
test.describe('MAINT-02: assets', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Assets Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('a saved asset reaches the server and shows its fields when reopened', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/maintenance/assets');
    await expect(page.getByText('No assets yet')).toBeVisible();
    await page.getByRole('button', { name: 'New asset' }).click();
    await page.getByLabel('Name').fill('Boiler');
    await page.getByLabel('Brand').fill('Vaillant');
    await page.getByLabel('Serial number').fill('SN-1');
    await page.getByLabel('Room').fill('Cellar');
    await page.getByLabel('Warranty until').fill('2030-01-01');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByRole('heading', { name: 'Boiler' })).toBeVisible();

    await expect
      .poll(async () => {
        const { data } = await adminClient().from('asset').select('serial, brand, room').eq('household_id', householdId).eq('name', 'Boiler');
        return data?.[0];
      })
      .toEqual({ serial: 'SN-1', brand: 'Vaillant', room: 'Cellar' });

    await page.goto('/maintenance/assets');
    await expect(page.getByRole('region', { name: 'Cellar' }).getByText('Boiler')).toBeVisible();
    await expect(page.getByText(/Warranty until/)).toBeVisible();
    await page.getByText('Boiler').click();
    await page.getByRole('button', { name: 'Edit' }).click();
    await page.getByLabel('Serial number').fill('SN-2');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByText('SN-2')).toBeVisible();
  });
});
