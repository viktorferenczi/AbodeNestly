-- PANT-16-sync: notification rows carry sync fields, so the inbox can be pulled; a member sees only their own.
begin;
create extension if not exists pgtap with schema extensions;
select plan(7);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
reset role;

insert into public.member (household_id, user_id, role) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-0000000000a2', 'member');
insert into public.notification (id, household_id, user_id, type, title, body) values
  ('00000000-0000-0000-0000-00000000c001', current_setting('test.home')::uuid, '00000000-0000-0000-0000-0000000000a1', 'eat_soon', 'Eat soon', 'Milk'),
  ('00000000-0000-0000-0000-00000000c002', current_setting('test.home')::uuid, '00000000-0000-0000-0000-0000000000a2', 'eat_soon', 'Eat soon', 'Milk');

select isnt((select sync_seq from public.notification where id = '00000000-0000-0000-0000-00000000c001'), null,
  'PANT-16: a new notification gets a sync_seq');
select is((select sync_seq > 0 from public.notification where id = '00000000-0000-0000-0000-00000000c001'), true,
  'PANT-16: the sequence value is real');

create temp table seen_before as select sync_seq from public.notification where id = '00000000-0000-0000-0000-00000000c001';
update public.notification set read_at = now() where id = '00000000-0000-0000-0000-00000000c001';
select ok((select n.sync_seq > b.sync_seq from public.notification n, seen_before b where n.id = '00000000-0000-0000-0000-00000000c001'),
  'PANT-16: marking a row read bumps its sync_seq so other devices pull it');

select has_index('public', 'notification', 'notification_sync_idx', 'PANT-16: the pull index exists');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select is((select count(*)::int from public.notification where household_id = current_setting('test.home')::uuid), 1,
  'PANT-16: a member sees only their own notice, not another member''s in the same household');
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is((select user_id::text from public.notification where household_id = current_setting('test.home')::uuid),
  '00000000-0000-0000-0000-0000000000a2', 'PANT-16: and the other member sees theirs');
reset role;

select is((select count(*)::int from pg_publication_tables where pubname = 'supabase_realtime' and tablename = 'notification'), 1,
  'PANT-16: notification is published to Realtime');

select * from finish();
rollback;
