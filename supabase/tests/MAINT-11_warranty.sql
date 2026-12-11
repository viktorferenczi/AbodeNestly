-- MAINT-11-db: the daily job writes one warranty notice per member for an asset whose warranty ends in exactly 30 days.
-- a1 owns Home, a2 is a member, a3 left. Cabin has the maintenance module off.
begin;
create extension if not exists pgtap with schema extensions;
select plan(13);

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

insert into public.asset (id, household_id, name, warranty_until, deleted_at) values
  ('00000000-0000-0000-0000-00000000d001', current_setting('test.home')::uuid, 'Boiler', current_date + 30, null),
  ('00000000-0000-0000-0000-00000000d002', current_setting('test.home')::uuid, 'Dishwasher', current_date + 29, null),
  ('00000000-0000-0000-0000-00000000d003', current_setting('test.home')::uuid, 'Fridge', current_date + 31, null),
  ('00000000-0000-0000-0000-00000000d004', current_setting('test.home')::uuid, 'Old oven', current_date + 30, now()),
  ('00000000-0000-0000-0000-00000000d005', current_setting('test.home')::uuid, 'No warranty', null, null),
  ('00000000-0000-0000-0000-00000000d006', current_setting('test.cabin')::uuid, 'Cabin stove', current_date + 30, null);

select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-11: the job runs');

-- AC1: exactly 30 days gives one notice per member who has not left
select results_eq($$select user_id::text from public.notification
  where type = 'warranty' and data->>'asset_id' = '00000000-0000-0000-0000-00000000d001' order by user_id$$,
  $$values ('00000000-0000-0000-0000-0000000000a1'), ('00000000-0000-0000-0000-0000000000a2')$$,
  'MAINT-11: AC1 every active member gets one row');
select results_eq($$select title, body, household_id = current_setting('test.home')::uuid, sent_at is null, read_at is null
  from public.notification where user_id = '00000000-0000-0000-0000-0000000000a1' and type = 'warranty'$$,
  $$values ('Warranty ending'::text, 'Boiler warranty ends ' || to_char(current_date + 30, 'DD Mon'), true, true, true)$$,
  'MAINT-11: AC1 the notice names the asset and the date, unsent and unread');
select is((select count(*)::int from public.notification where user_id = '00000000-0000-0000-0000-0000000000a3'),
  0, 'MAINT-11: a member who left gets nothing');

-- AC2: 29 and 31 days, a deleted asset and an asset without a date get nothing
select is((select count(*)::int from public.notification where data->>'asset_id' = '00000000-0000-0000-0000-00000000d002'),
  0, 'MAINT-11: AC2 29 days gets nothing');
select is((select count(*)::int from public.notification where data->>'asset_id' = '00000000-0000-0000-0000-00000000d003'),
  0, 'MAINT-11: AC2 31 days gets nothing');
select is((select count(*)::int from public.notification where data->>'asset_id' in
  ('00000000-0000-0000-0000-00000000d004', '00000000-0000-0000-0000-00000000d005')),
  0, 'MAINT-11: a deleted asset and an asset without a date get nothing');

-- AC3: maintenance off
select is((select count(*)::int from public.notification where household_id = current_setting('test.cabin')::uuid),
  0, 'MAINT-11: AC3 a household with the maintenance module off gets nothing');

-- the same day again inserts nothing
select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-11: the job runs again');
select is((select count(*)::int from public.notification where type = 'warranty'), 2, 'MAINT-11: no second row the same day');

-- AC3: preference off for one member; a preference for another type does not matter
delete from public.notification;
insert into public.notification_pref (user_id, household_id, type, enabled) values
  ('00000000-0000-0000-0000-0000000000a2', current_setting('test.home')::uuid, 'warranty', false),
  ('00000000-0000-0000-0000-0000000000a1', current_setting('test.home')::uuid, 'task_due', false);
select lives_ok($$select public.enqueue_daily_notifications()$$, 'MAINT-11: the job runs with a preference off');
select results_eq($$select user_id::text from public.notification where type = 'warranty'$$,
  $$values ('00000000-0000-0000-0000-0000000000a1')$$, 'MAINT-11: AC3 the member with warranty off gets nothing');

-- the window: a notice older than a day no longer blocks a new one
update public.notification set created_at = now() - interval '2 days' where type = 'warranty';
select public.enqueue_daily_notifications();
select is((select count(*)::int from public.notification where type = 'warranty'), 2,
  'MAINT-11: a day-old notice does not block a new one');

select * from finish();
rollback;
