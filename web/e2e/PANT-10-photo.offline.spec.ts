import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// A 1x1 transparent PNG.
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');

// TESTING §6. The photo bytes queue until the device is online; the sheet shows no error meanwhile.
test.describe('PANT-10: photo of a pantry item, offline', () => {
  let user: E2eUser;
  let householdId: string;
  let itemId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Pantry Photo Offline', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: place, error: locError } = await admin.from('location').insert({ household_id: householdId, name: 'Fridge', kind: 'fridge' }).select('id').single();
    if (locError) throw locError;
    const { data: item, error: itemError } = await admin
      .from('pantry_item')
      .insert({ household_id: householdId, name: 'Milk', location_id: place.id as string })
      .select('id')
      .single();
    if (itemError) throw itemError;
    itemId = item.id as string;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('a photo picked offline is queued, then uploads and shows once the network is back', async ({ page, context }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/pantry');
    await page.getByRole('button', { name: /^Milk/ }).click();
    await expect(page.getByRole('heading', { name: 'Edit item' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Add photo' })).toBeEnabled();

    await context.setOffline(true);
    await page.getByTestId('attachments.photo').setInputFiles({ name: 'milk.png', mimeType: 'image/png', buffer: PNG });
    await expect(page.getByText("Will upload when you're online")).toBeVisible();
    await expect(page.getByRole('alert')).toHaveCount(0);
    await expect(page.getByTestId('attachments.queuedItem')).toHaveCount(1);

    await context.setOffline(false);
    await expect(page.getByTestId('attachments.item')).toHaveCount(1);
    await expect(page.getByTestId('attachments.queuedItem')).toHaveCount(0);
    const { data } = await adminClient().from('attachment').select('entity, entity_id, mime').eq('household_id', householdId);
    expect(data).toEqual([{ entity: 'pantry_item', entity_id: itemId, mime: 'image/png' }]);
  });
});
