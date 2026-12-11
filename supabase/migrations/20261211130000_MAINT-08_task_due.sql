-- MAINT-08-db: the daily task-due notice. `create or replace` of enqueue_daily_notifications() (PANT-16-db made it with
-- the eat-soon insert, which is kept below unchanged) adding the task_due insert. The cron job and the revoke from
-- PANT-16 stay as they are. The warranty insert is MAINT-11-db and is not here yet.
--
-- Difference from the function in docs/schema.sql: a household that was deleted gets nothing (`h.deleted_at is null`),
-- as the eat-soon insert.
-- Rules (SPEC §10, §4 MAINT-08): a live task whose next_due is today or earlier, the maintenance module on, a member who
-- has not left, and the task assigned to nobody (every member gets a row) or to that member (only they do).
-- notification_pref for task_due is respected (a missing row means on). Deduplicated per task and member over one day,
-- so a second run the same day inserts nothing.

create or replace function enqueue_daily_notifications() returns void
language plpgsql security definer set search_path = public as $$
begin
  -- eat soon (3 days)
  insert into notification(household_id, user_id, type, title, body, data)
  select p.household_id, m.user_id, 'eat_soon',
         'Eat soon', p.name || ' expires ' || to_char(p.expires_at, 'DD Mon'),
         jsonb_build_object('pantry_item_id', p.id)
  from pantry_item p
  join household h on h.id = p.household_id and h.module_pantry and h.deleted_at is null
  join member m on m.household_id = p.household_id and m.left_at is null
  left join notification_pref np on np.user_id = m.user_id and np.household_id = p.household_id and np.type = 'eat_soon'
  where p.deleted_at is null and p.expires_at between current_date and current_date + 3
    and coalesce(np.enabled, true)
    and not exists (select 1 from notification n where n.type='eat_soon' and n.user_id=m.user_id
                    and n.data->>'pantry_item_id' = p.id::text and n.created_at > now() - interval '3 days');

  -- tasks due today / overdue
  insert into notification(household_id, user_id, type, title, body, data)
  select t.household_id, m.user_id, 'task_due', 'Maintenance due', t.title,
         jsonb_build_object('task_id', t.id)
  from maint_task t
  join household h on h.id = t.household_id and h.module_maintenance and h.deleted_at is null
  join member m on m.household_id = t.household_id and m.left_at is null
       and (t.assigned_to is null or t.assigned_to = m.user_id)
  left join notification_pref np on np.user_id = m.user_id and np.household_id = t.household_id and np.type = 'task_due'
  where t.deleted_at is null and t.next_due <= current_date and coalesce(np.enabled, true)
    and not exists (select 1 from notification n where n.type='task_due' and n.user_id=m.user_id
                    and n.data->>'task_id' = t.id::text and n.created_at > now() - interval '1 day');
end $$;
revoke execute on function enqueue_daily_notifications() from public, anon, authenticated, service_role;
