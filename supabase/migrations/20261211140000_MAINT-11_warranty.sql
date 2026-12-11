-- MAINT-11-db: the warranty notice. `create or replace` of enqueue_daily_notifications() (MAINT-08-db made it with the
-- eat-soon and task_due inserts, kept below unchanged) adding the warranty insert with the filters the §14 draft lacked. The cron job
-- and the revoke stay as they are.
--
-- Difference from the baseline in docs/schema.sql: the warranty insert now joins household (module_maintenance on and
-- the household not deleted), joins notification_pref for type 'warranty' (a missing row means on), and is deduplicated
-- per asset and member over one day, so a second run the same day inserts nothing. Exactly 30 days: 29 and 31 are skipped.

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

  -- warranty expiring in 30 days
  insert into notification(household_id, user_id, type, title, body, data)
  select a.household_id, m.user_id, 'warranty', 'Warranty ending', a.name || ' warranty ends ' || to_char(a.warranty_until, 'DD Mon'),
         jsonb_build_object('asset_id', a.id)
  from asset a
  join household h on h.id = a.household_id and h.module_maintenance and h.deleted_at is null
  join member m on m.household_id = a.household_id and m.left_at is null
  left join notification_pref np on np.user_id = m.user_id and np.household_id = a.household_id and np.type = 'warranty'
  where a.deleted_at is null and a.warranty_until = current_date + 30 and coalesce(np.enabled, true)
    and not exists (select 1 from notification n where n.type='warranty' and n.user_id=m.user_id
                    and n.data->>'asset_id' = a.id::text and n.created_at > now() - interval '1 day');
end $$;
revoke execute on function enqueue_daily_notifications() from public, anon, authenticated, service_role;
