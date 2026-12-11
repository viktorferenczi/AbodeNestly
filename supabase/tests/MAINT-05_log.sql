-- MAINT-05-db: log rows written directly by a member as a synced client does.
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

-- AC1: a member inserts a log with a cost; the numeric cost is stored exactly
select lives_ok($$insert into public.maint_log (household_id, done_at, done_by, cost, notes)
  values (current_setting('test.home')::uuid, '2026-12-01', '00000000-0000-0000-0000-0000000000a1', 123.45, 'Replaced the filter')$$,
  'MAINT-05: AC1 member inserts a log with a cost');
select results_eq($$select cost, notes from public.maint_log where household_id = current_setting('test.home')::uuid$$,
  $$values (123.45::numeric, 'Replaced the filter'::text)$$, 'MAINT-05: AC1 the numeric cost is stored');
select lives_ok($$insert into public.maint_log (household_id) values (current_setting('test.home')::uuid)$$,
  'MAINT-05: a log without cost, task, asset or contractor is stored');
select is((select done_at from public.maint_log where cost is null), current_date,
  'MAINT-05: done_at defaults to today');

-- AC2: done_at is a date column, and a value that is not a date is rejected
select is((select data_type from information_schema.columns
  where table_schema = 'public' and table_name = 'maint_log' and column_name = 'done_at'), 'date',
  'MAINT-05: AC2 done_at is a date column');
select throws_ok($$insert into public.maint_log (household_id, done_at)
  values (current_setting('test.home')::uuid, 'not a date')$$, '22007', null, 'MAINT-05: AC2 a value that is not a date is rejected');

-- AC3: a non-member sees nothing and cannot write into the household
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.maint_log where household_id = current_setting('test.home')::uuid$$,
  'MAINT-05: AC3 non-member sees no logs of Home');
select throws_ok($$insert into public.maint_log (household_id, cost)
  values (current_setting('test.home')::uuid, 1)$$, '42501', null,
  'MAINT-05: a non-member cannot insert into another household');

select * from finish();
rollback;
