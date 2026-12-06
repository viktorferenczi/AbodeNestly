-- MAINT-03-db: maint_task rows written directly by a member as a synced client does.
begin;
create extension if not exists pgtap with schema extensions;
select plan(11);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member inserts a recurring task; the rrule and the due date are stored
select lives_ok($$insert into public.maint_task (household_id, title, rrule, next_due, season)
  values (current_setting('test.home')::uuid, 'Clean gutters', 'FREQ=YEARLY;BYMONTH=10', '2026-10-15', 'autumn')$$,
  'MAINT-03: AC1 member inserts a recurring task');
select results_eq($$select title, rrule, next_due, season from public.maint_task
  where household_id = current_setting('test.home')::uuid$$,
  $$values ('Clean gutters'::text, 'FREQ=YEARLY;BYMONTH=10'::text, '2026-10-15'::date, 'autumn'::text)$$,
  'MAINT-03: AC1 rrule and next_due are stored');

-- A one-off task keeps rrule null
select lives_ok($$insert into public.maint_task (household_id, title, next_due)
  values (current_setting('test.home')::uuid, 'Call the plumber', '2026-12-20')$$,
  'MAINT-03: a one-off task is stored');
select is((select rrule from public.maint_task where title = 'Call the plumber'), null,
  'MAINT-03: a one-off task has no rrule');

-- AC2: next_due is a date, with no time component
select is((select pg_typeof(next_due)::text from public.maint_task where title = 'Clean gutters'), 'date',
  'MAINT-03: AC2 next_due is a date');

-- A blank title and an unknown season are rejected
select throws_ok($$insert into public.maint_task (household_id, title)
  values (current_setting('test.home')::uuid, '  ')$$, '23514', null, 'MAINT-03: a blank title is rejected');
select throws_ok($$insert into public.maint_task (household_id, title, season)
  values (current_setting('test.home')::uuid, 'Odd season', 'monsoon')$$, '23514', null,
  'MAINT-03: an unknown season is rejected');

-- AC3: a non-member sees nothing and cannot write into the household
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.maint_task where household_id = current_setting('test.home')::uuid$$,
  'MAINT-03: AC3 non-member sees no tasks of Home');
select throws_ok($$insert into public.maint_task (household_id, title)
  values (current_setting('test.home')::uuid, 'Intruder')$$, '42501', null,
  'MAINT-03: a non-member cannot insert into another household');
select is_empty($$with u as (update public.maint_task set title = 'Hijacked' returning 1) select * from u$$,
  'MAINT-03: AC3 non-member update matches 0 rows');

-- Deleting a task keeps the shopping line that points at it (list_item_task_fk is on delete set null)
reset role;
insert into public.list_item (id, household_id, list_id, name, maint_task_id)
  select '00000000-0000-0000-0000-00000000d001', t.household_id, l.id, 'Gutter brush', t.id
  from public.maint_task t join public.shopping_list l on l.household_id = t.household_id and l.name = 'Groceries'
  where t.title = 'Clean gutters';
delete from public.maint_task where title = 'Clean gutters';
select is((select maint_task_id from public.list_item where id = '00000000-0000-0000-0000-00000000d001'), null,
  'MAINT-03: deleting a task keeps its list line and clears the link');

select * from finish();
rollback;
