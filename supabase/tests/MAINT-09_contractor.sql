-- MAINT-09-db: contractor rows written directly by a member as a synced client does.
begin;
create extension if not exists pgtap with schema extensions;
select plan(8);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member inserts a contractor with name, trade, phone and email; the row is stored
select lives_ok($$insert into public.contractor (household_id, name, trade, phone, email)
  values (current_setting('test.home')::uuid, 'Pat Plumber', 'plumber', '+36 1 555 0100', 'pat@example.com')$$,
  'MAINT-09: AC1 member inserts a contractor');
select results_eq($$select name, trade, phone, email from public.contractor
  where household_id = current_setting('test.home')::uuid$$,
  $$values ('Pat Plumber'::text, 'plumber'::text, '+36 1 555 0100'::text, 'pat@example.com'::text)$$,
  'MAINT-09: AC1 the fields are stored');

-- AC2: a null phone and email (and trade and notes) are stored
select lives_ok($$insert into public.contractor (household_id, name)
  values (current_setting('test.home')::uuid, 'Sam Sparky')$$,
  'MAINT-09: AC2 a contractor without phone and email is stored');
select results_eq($$select phone, email from public.contractor where name = 'Sam Sparky'$$,
  $$values (null::text, null::text)$$, 'MAINT-09: AC2 phone and email are null');

-- A blank name is rejected
select throws_ok($$insert into public.contractor (household_id, name)
  values (current_setting('test.home')::uuid, '  ')$$, '23514', null, 'MAINT-09: a blank name is rejected');

-- AC3: a non-member sees nothing and cannot write into the household
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.contractor where household_id = current_setting('test.home')::uuid$$,
  'MAINT-09: AC3 non-member sees no contractors of Home');
select throws_ok($$insert into public.contractor (household_id, name)
  values (current_setting('test.home')::uuid, 'Intruder')$$, '42501', null,
  'MAINT-09: a non-member cannot insert into another household');
select is_empty($$with u as (update public.contractor set name = 'Hijacked' returning 1) select * from u$$,
  'MAINT-09: AC3 non-member update matches 0 rows');

select * from finish();
rollback;
