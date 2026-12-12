import { expect, test } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { adminClient, createUser, deleteUser, signInWithMagicLink, type E2eUser } from './helpers/auth.ts';

// E2E-MAINT-3: Export PDF downloads a non-empty file.
test.describe('MAINT-13: export the log as a PDF', () => {
  let user: E2eUser;
  let householdId: string;

  test.beforeAll(async () => {
    user = await createUser();
    const admin = adminClient();
    const { data, error } = await admin.from('household').insert({ name: 'Export Home', created_by: user.id }).select('id').single();
    if (error) throw error;
    householdId = data.id as string;
    const { error: memberError } = await admin.from('member').insert({ household_id: householdId, user_id: user.id, role: 'owner' });
    if (memberError) throw memberError;
    const { data: task, error: taskError } = await admin.from('maint_task').insert({ household_id: householdId, title: 'Service boiler', rrule: 'FREQ=YEARLY', next_due: '2030-03-12' }).select('id').single();
    if (taskError) throw taskError;
    const { error: logError } = await admin.from('maint_log').insert({ household_id: householdId, task_id: task.id as string, done_at: '2026-11-02', cost: 49.9, notes: 'Flushed' });
    if (logError) throw logError;
  });

  test.afterAll(async () => {
    await adminClient().from('household').delete().eq('id', householdId);
    await deleteUser(user);
  });

  test('Export PDF downloads a non-empty PDF', async ({ page }) => {
    await signInWithMagicLink(page, user);
    await page.goto('/maintenance/log');
    const download = page.waitForEvent('download');
    await page.getByRole('button', { name: 'Export PDF' }).click();
    const file = await download;
    expect(file.suggestedFilename()).toMatch(/\.pdf$/);
    const path = await file.path();
    const bytes = await readFile(path);
    expect(bytes.length).toBeGreaterThan(100);
    expect(bytes.subarray(0, 4).toString()).toBe('%PDF');
  });
});
