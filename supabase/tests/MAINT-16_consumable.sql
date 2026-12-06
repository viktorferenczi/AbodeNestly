-- MAINT-16-db: task_consumable rows written directly by a member as a synced client does.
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
insert into public.maint_task (id, household_id, title)
  values ('00000000-0000-0000-0000-00000000e001', current_setting('test.home')::uuid, 'Repaint fence');

-- AC1: a member inserts a consumable on their task; the row is stored
select lives_ok($$insert into public.task_consumable (household_id, task_id, name, quantity, unit)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000e001', 'Wood stain', 2, 'l')$$,
  'MAINT-16: AC1 member inserts a consumable');
select results_eq($$select name, quantity, unit from public.task_consumable
  where task_id = '00000000-0000-0000-0000-00000000e001'$$,
  $$values ('Wood stain'::text, 2::numeric, 'l'::text)$$, 'MAINT-16: AC1 the fields are stored');

-- AC2: a null quantity is stored
select lives_ok($$insert into public.task_consumable (household_id, task_id, name)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000e001', 'Brushes')$$,
  'MAINT-16: AC2 a consumable without a quantity is stored');
select is((select quantity from public.task_consumable where name = 'Brushes'), null,
  'MAINT-16: AC2 quantity is null');

-- A blank name is rejected
select throws_ok($$insert into public.task_consumable (household_id, task_id, name)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000e001', ' ')$$,
  '23514', null, 'MAINT-16: a blank name is rejected');

-- AC3: a non-member sees nothing and cannot write
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.task_consumable where household_id = current_setting('test.home')::uuid$$,
  'MAINT-16: AC3 non-member sees no consumables of Home');
select throws_ok($$insert into public.task_consumable (household_id, task_id, name)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000e001', 'Intruder')$$,
  '42501', null, 'MAINT-16: a non-member cannot insert into another household');

-- Deleting the task removes its consumables (on delete cascade)
reset role;
delete from public.maint_task where id = '00000000-0000-0000-0000-00000000e001';
select is((select count(*)::int from public.task_consumable), 0, 'MAINT-16: deleting a task removes its consumables');

select * from finish();
rollback;
