-- MAINT-08-db: the daily job writes task_due notices to the assignee or to everyone, once per day.
-- a1 owns Home, a2 is a member, a3 left. Cabin has the maintenance module off.
begin;
create extension if not exists pgtap with schema extensions;
select plan(16);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a3', 'a3@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
reset role;

insert into public.member (household_id, user_id, role, left_at) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-0000000000a2', 'member', null),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-0000000000a3', 'member', now());
update public.household set module_maintenance = false where id = current_setting('test.cabin')::uuid;

insert into public.maint_task (id, household_id, title, next_due, assigned_to, deleted_at) values
  ('00000000-0000-0000-0000-00000000c001', current_setting('test.home')::uuid, 'Everyone', current_date, null, null),
  ('00000000-0000-0000-0000-00000000c002', current_setting('test.home')::uuid, 'Only a2', current_date - 3, '00000000-0000-0000-0000-0000000000a2', null),
  ('00000000-0000-0000-0000-00000000c003', current_setting('test.home')::uuid, 'Tomorrow', current_date + 1, null, null),
  ('00000000-0000-0000-0000-00000000c004', current_setting('test.home')::uuid, 'Deleted', current_date, null, now()),
  ('00000000-0000-0000-0000-00000000c005', current_setting('test.home')::uuid, 'No date', null, null, null),
  ('00000000-0000-0000-0000-00000000c006', current_setting('test.cabin')::uuid, 'Cabin gutters', current_date, null, null);

select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-08: the job runs');

-- AC1: a task due today with no assignee reaches every member who has not left
select results_eq($$select user_id::text from public.notification
  where type = 'task_due' and data->>'task_id' = '00000000-0000-0000-0000-00000000c001' order by user_id$$,
  $$values ('00000000-0000-0000-0000-0000000000a1'), ('00000000-0000-0000-0000-0000000000a2')$$,
  'MAINT-08: AC1 every active member gets one row');
select results_eq($$select title, body, household_id = current_setting('test.home')::uuid, sent_at is null, read_at is null
  from public.notification where user_id = '00000000-0000-0000-0000-0000000000a1'
  and data->>'task_id' = '00000000-0000-0000-0000-00000000c001'$$,
  $$values ('Maintenance due'::text, 'Everyone'::text, true, true, true)$$,
  'MAINT-08: AC1 the notice names the task, unsent and unread');

-- AC2: an assigned task (overdue) reaches only the assignee
select results_eq($$select user_id::text from public.notification where data->>'task_id' = '00000000-0000-0000-0000-00000000c002'$$,
  $$values ('00000000-0000-0000-0000-0000000000a2')$$, 'MAINT-08: AC2 only the assignee gets an overdue assigned task');

-- Not due, deleted, or without a date: nothing
select is((select count(*)::int from public.notification where data->>'task_id' = '00000000-0000-0000-0000-00000000c003'),
  0, 'MAINT-08: a task due tomorrow gets nothing');
select is((select count(*)::int from public.notification where data->>'task_id' = '00000000-0000-0000-0000-00000000c004'),
  0, 'MAINT-08: a deleted task gets nothing');
select is((select count(*)::int from public.notification where data->>'task_id' = '00000000-0000-0000-0000-00000000c005'),
  0, 'MAINT-08: a task without a due date gets nothing');
select is((select count(*)::int from public.notification where user_id = '00000000-0000-0000-0000-0000000000a3'),
  0, 'MAINT-08: a member who left gets nothing');
select is((select count(*)::int from public.notification where type = 'task_due'), 3, 'MAINT-08: two members for one task, one for the other');

-- AC3: maintenance off
select is((select count(*)::int from public.notification where household_id = current_setting('test.cabin')::uuid),
  0, 'MAINT-08: AC3 a household with the maintenance module off gets nothing');

-- AC3: the same day again inserts nothing
select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-08: AC3 the job runs again');
select is((select count(*)::int from public.notification where type = 'task_due'), 3, 'MAINT-08: AC3 no second row the same day');

-- AC3: preference off for one member; a preference for another type does not matter
insert into public.notification_pref (user_id, household_id, type, enabled) values
  ('00000000-0000-0000-0000-0000000000a2', current_setting('test.home')::uuid, 'task_due', false),
  ('00000000-0000-0000-0000-0000000000a1', current_setting('test.home')::uuid, 'eat_soon', false);
insert into public.maint_task (id, household_id, title, next_due) values
  ('00000000-0000-0000-0000-00000000c007', current_setting('test.home')::uuid, 'Filters', current_date);
select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-08: the job runs with a preference off');
select results_eq($$select user_id::text from public.notification where data->>'task_id' = '00000000-0000-0000-0000-00000000c007'$$,
  $$values ('00000000-0000-0000-0000-0000000000a1')$$, 'MAINT-08: AC3 the member with task_due off gets nothing');

-- The window: a notice older than a day no longer blocks a new one
update public.notification set created_at = now() - interval '2 days'
  where data->>'task_id' = '00000000-0000-0000-0000-00000000c001' and user_id = '00000000-0000-0000-0000-0000000000a1';
select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-08: the job runs the next day');
select is((select count(*)::int from public.notification where data->>'task_id' = '00000000-0000-0000-0000-00000000c001'
  and user_id = '00000000-0000-0000-0000-0000000000a1'), 2, 'MAINT-08: a day-old notice does not block a new one');

select * from finish();
rollback;
