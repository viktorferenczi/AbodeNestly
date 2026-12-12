import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-MAINT-1 (tasks part): create a recurring task, see its schedule line, and find it on the server.
test.describe('MAINT-03: recurring tasks', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Tasks Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('a quarterly task shows "Every 3 months" and reaches the server with its RRULE', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/maintenance/tasks');
    await expect(page.getByText('No tasks yet')).toBeVisible();
    await page.getByRole('button', { name: 'New task' }).click();
    await page.getByLabel('Title').fill('Service boiler');
    await page.getByRole('radio', { name: 'Every 3 months' }).check({ force: true });
    await page.getByLabel('Next due').fill('2030-03-12');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByTestId('schedule-line')).toContainText('Every 3 months · next');

    await expect
      .poll(async () => {
        const { data } = await adminClient().from('maint_task').select('rrule, next_due').eq('household_id', householdId).eq('title', 'Service boiler');
        return data?.[0];
      })
      .toEqual({ rrule: 'FREQ=MONTHLY;INTERVAL=3', next_due: '2030-03-12' });
  });
});
