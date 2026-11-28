-- PANT-01-db: location rows written directly by a member as a synced client does.
begin;
create extension if not exists pgtap with schema extensions;
select plan(17);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member inserts a location of kind other; the row is stored
select lives_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, 'Garage shelf', 'other')$$,
  'PANT-01: AC1 member inserts a location of kind other');
select results_eq($$select name, kind from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Garage shelf'$$,
  $$values ('Garage shelf'::text, 'other'::text)$$, 'PANT-01: AC1 name and kind are stored');

-- AC1: updates and soft deletes are member writes too
select lives_ok($$update public.location set name = 'Garage rack'
  where household_id = current_setting('test.home')::uuid and name = 'Garage shelf'$$,
  'PANT-01: AC1 member renames a location');
select lives_ok($$update public.location set deleted_at = now()
  where household_id = current_setting('test.home')::uuid and name = 'Garage rack'$$,
  'PANT-01: AC1 member soft-deletes a location');
select ok((select deleted_at is not null from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Garage rack'),
  'PANT-01: AC1 deleted_at is stored');

-- AC2: a kind outside fridge, freezer, pantry and other is rejected (the check is case-sensitive)
select throws_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, 'Wine cellar', 'cellar')$$,
  '23514', null, 'PANT-01: AC2 unknown kind is rejected');
select throws_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, 'Empty kind', '')$$,
  '23514', null, 'PANT-01: AC2 empty kind is rejected');
select throws_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, 'Capital kind', 'Fridge')$$,
  '23514', null, 'PANT-01: AC2 kind is case-sensitive');

-- A blank name is rejected
select throws_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, '   ', 'other')$$,
  '23514', null, 'PANT-01: a blank name is rejected');

-- kind defaults to pantry
select lives_ok($$insert into public.location (household_id, name)
  values (current_setting('test.home')::uuid, 'Default kind')$$,
  'PANT-01: a location without kind is accepted');
select is((select kind from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Default kind'), 'pantry',
  'PANT-01: kind defaults to pantry');

-- sync_seq moves forward on update
select set_config('test.seq', (select sync_seq::text from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Default kind'), true);
update public.location set name = 'Default kind 2'
  where household_id = current_setting('test.home')::uuid and name = 'Default kind';
select cmp_ok((select sync_seq from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Default kind 2'), '>',
  current_setting('test.seq')::bigint, 'PANT-01: sync_seq increases on update');

-- (id, household_id) is unique, so PANT-02-db can use a same-household composite FK
select ok(exists (select 1 from pg_constraint
  where conrelid = 'public.location'::regclass and conname = 'location_id_household_uk' and contype = 'u'),
  'PANT-01: location has a unique (id, household_id) key');

-- AC3: a non-member sees nothing and cannot write
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.location where household_id = current_setting('test.home')::uuid$$,
  'PANT-01: AC3 non-member sees no locations of Home');
select throws_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, 'Intruder', 'other')$$,
  '42501', null, 'PANT-01: AC3 non-member cannot insert into another household');
select is((with u as (update public.location set name = 'Hacked'
  where household_id = current_setting('test.home')::uuid returning 1) select count(*)::int from u), 0,
  'PANT-01: AC3 non-member update changes 0 rows');
reset role;

select ok(exists (select 1 from pg_publication_tables
  where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'location'),
  'PANT-01: location is in the realtime publication');

select * from finish();
rollback;
