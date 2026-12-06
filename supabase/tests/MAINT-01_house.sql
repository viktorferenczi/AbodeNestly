-- MAINT-01-db: house rows written directly by a member as a synced client does.
begin;
create extension if not exists pgtap with schema extensions;
select plan(9);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member inserts a house; the row is stored with every field
select lives_ok($$insert into public.house (household_id, name, address, build_year, notes)
  values (current_setting('test.home')::uuid, 'Maple House', '1 Maple St', 1987, 'Roof redone 2019')$$,
  'MAINT-01: AC1 member inserts a house');
select results_eq($$select name, address, build_year, notes from public.house
  where household_id = current_setting('test.home')::uuid$$,
  $$values ('Maple House'::text, '1 Maple St'::text, 1987, 'Roof redone 2019'::text)$$,
  'MAINT-01: AC1 the fields are stored');

-- AC2: a null build year (and null address and notes) is stored
select lives_ok($$insert into public.house (household_id, name)
  values (current_setting('test.home')::uuid, 'Cabin by the lake')$$,
  'MAINT-01: AC2 a house without a build year is stored');
select is((select build_year from public.house where name = 'Cabin by the lake'), null,
  'MAINT-01: AC2 build_year is null');

-- A blank name and an out-of-range year are rejected
select throws_ok($$insert into public.house (household_id, name)
  values (current_setting('test.home')::uuid, '  ')$$, '23514', null, 'MAINT-01: a blank name is rejected');
select throws_ok($$insert into public.house (household_id, name, build_year)
  values (current_setting('test.home')::uuid, 'Old', 87)$$, '23514', null, 'MAINT-01: a two-digit year is rejected');

-- AC3: a non-member sees nothing and cannot write into the household
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.house where household_id = current_setting('test.home')::uuid$$,
  'MAINT-01: AC3 non-member sees no houses of Home');
select throws_ok($$insert into public.house (household_id, name)
  values (current_setting('test.home')::uuid, 'Intruder')$$, '42501', null,
  'MAINT-01: a non-member cannot insert into another household');
select is_empty($$with u as (update public.house set name = 'Hijacked' returning 1) select * from u$$,
  'MAINT-01: AC3 non-member update matches 0 rows');

select * from finish();
rollback;
