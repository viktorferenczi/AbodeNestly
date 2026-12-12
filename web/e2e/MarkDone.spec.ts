import { expect, test } from '@playwright/test';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-MAINT-1 (mark done part): mark a recurring task done, see the rolled date, and find the log on the server.
test.describe('MAINT-05: mark done', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Done Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { error: taskError } = await admin.from('maint_task').insert({ household_id: householdId, title: 'Service boiler', rrule: 'FREQ=MONTHLY;INTERVAL=3', next_due: '2030-03-12' });
    if (taskError) throw taskError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('marking done writes a log entry and rolls the next due date', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/maintenance/tasks');
    await page.getByText('Service boiler').click();
    await page.getByRole('button', { name: 'Mark done' }).click();
    await page.getByLabel('Cost').fill('49.90');
    await page.getByLabel('Notes').fill('Flushed and bled');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByTestId('next-due')).toContainText('Next due:');

    await expect
      .poll(async () => {
        const { data } = await adminClient().from('maint_log').select('cost, notes').eq('household_id', householdId);
        return data?.[0];
      })
      .toEqual({ cost: 49.9, notes: 'Flushed and bled' });
    const { data: task } = await adminClient().from('maint_task').select('next_due').eq('household_id', householdId).single();
    expect(task?.next_due).not.toBe('2030-03-12');
  });
});
