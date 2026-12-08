-- PANT-16-db: the daily job writes one eat_soon notification per item and member, once per window.
-- a1 owns Home, a2 is a member, a3 left. Cabin has the pantry module off.
begin;
create extension if not exists pgtap with schema extensions;
select plan(23);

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
update public.household set module_pantry = false where id = current_setting('test.cabin')::uuid;

insert into public.pantry_item (id, household_id, name, expires_at, deleted_at) values
  ('00000000-0000-0000-0000-00000000b001', current_setting('test.home')::uuid, 'Milk', current_date + 2, null),
  ('00000000-0000-0000-0000-00000000b002', current_setting('test.home')::uuid, 'Today', current_date, null),
  ('00000000-0000-0000-0000-00000000b003', current_setting('test.home')::uuid, 'Edge', current_date + 3, null),
  ('00000000-0000-0000-0000-00000000b004', current_setting('test.home')::uuid, 'Later', current_date + 4, null),
  ('00000000-0000-0000-0000-00000000b005', current_setting('test.home')::uuid, 'Gone', current_date - 1, null),
  ('00000000-0000-0000-0000-00000000b006', current_setting('test.home')::uuid, 'Deleted', current_date + 1, now()),
  ('00000000-0000-0000-0000-00000000b007', current_setting('test.home')::uuid, 'Plain', null, null),
  ('00000000-0000-0000-0000-00000000b008', current_setting('test.cabin')::uuid, 'Cabin milk', current_date + 2, null);

select is((select count(*)::int from cron.job where jobname = 'daily-notifications' and schedule = '0 7 * * *'),
  1, 'PANT-16: the job is scheduled at 07:00 UTC');
select is(has_function_privilege('authenticated', 'public.enqueue_daily_notifications()', 'execute'),
  false, 'PANT-16: a signed-in user cannot run the job');

select lives_ok($$select public.enqueue_daily_notifications()$$, 'PANT-16: the job runs');

-- AC1: one eat_soon per member for an item expiring in 2 days
select results_eq($$select user_id::text from public.notification
  where type = 'eat_soon' and data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b001' order by user_id$$,
  $$values ('00000000-0000-0000-0000-0000000000a1'), ('00000000-0000-0000-0000-0000000000a2')$$,
  'PANT-16: AC1 one notice per active member for Milk');
select results_eq($$select title, body, household_id = current_setting('test.home')::uuid, sent_at is null, read_at is null
  from public.notification where user_id = '00000000-0000-0000-0000-0000000000a1'
  and data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b001'$$,
  $$values ('Eat soon'::text, 'Milk expires ' || to_char(current_date + 2, 'DD Mon'), true, true, true)$$,
  'PANT-16: AC1 the notice names the item and its date, unsent and unread');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b002'),
  2, 'PANT-16: an item that expires today counts');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b003'),
  2, 'PANT-16: an item that expires in exactly 3 days counts');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b004'),
  0, 'PANT-16: an item that expires in 4 days is left for later');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b005'),
  0, 'PANT-16: an item that has already expired gets no notice');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b006'),
  0, 'PANT-16: a deleted item gets no notice');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b007'),
  0, 'PANT-16: an item without an expiry gets no notice');
select is((select count(*)::int from public.notification where user_id = '00000000-0000-0000-0000-0000000000a3'),
  0, 'PANT-16: a member who left gets nothing');
select is((select count(*)::int from public.notification), 6, 'PANT-16: three items for two members, nothing else');

-- AC3: pantry off
select is((select count(*)::int from public.notification where household_id = current_setting('test.cabin')::uuid),
  0, 'PANT-16: AC3 a household with the pantry module off gets nothing');

-- AC2: the same day again inserts nothing
select lives_ok($$select public.enqueue_daily_notifications()$$, 'PANT-16: AC2 the job runs again');
select is((select count(*)::int from public.notification), 6, 'PANT-16: AC2 no second notice for the same item and member');

-- AC3: preference off for one member, on (no row) for the other
insert into public.notification_pref (user_id, household_id, type, enabled) values
  ('00000000-0000-0000-0000-0000000000a2', current_setting('test.home')::uuid, 'eat_soon', false),
  ('00000000-0000-0000-0000-0000000000a1', current_setting('test.home')::uuid, 'low_stock', false);
insert into public.pantry_item (id, household_id, name, expires_at) values
  ('00000000-0000-0000-0000-00000000b009', current_setting('test.home')::uuid, 'Bread', current_date + 1);
select lives_ok($$select public.enqueue_daily_notifications()$$, 'PANT-16: the job runs with a preference off');
select results_eq($$select user_id::text from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b009'$$,
  $$values ('00000000-0000-0000-0000-0000000000a1')$$,
  'PANT-16: AC3 the member with eat_soon off gets nothing, a preference for another type does not matter');

-- The window: a notice older than 3 days no longer blocks a new one
update public.notification set created_at = now() - interval '4 days'
  where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b001' and user_id = '00000000-0000-0000-0000-0000000000a1';
select lives_ok($$select public.enqueue_daily_notifications()$$, 'PANT-16: the job runs in the next window');
select is((select count(*)::int from public.notification where data->>'pantry_item_id' = '00000000-0000-0000-0000-00000000b001'
  and user_id = '00000000-0000-0000-0000-0000000000a1'), 2, 'PANT-16: an older notice does not block a new window');

-- RLS: a member reads only their own notifications
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select is((select count(*)::int from public.notification where user_id <> auth.uid()), 0, 'PANT-16: a member never sees another member''s notice');
select ok((select count(*) from public.notification) > 0, 'PANT-16: a member sees their own notices');
select throws_ok($$insert into public.device_token (user_id, platform, token)
  values ('00000000-0000-0000-0000-0000000000a2', 'ios', 'someone-else')$$, '42501', null,
  'PANT-16: a device token cannot be registered for another user');

select * from finish();
rollback;
