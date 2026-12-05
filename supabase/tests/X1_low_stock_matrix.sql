-- X1-db: the module matrix of the low-stock trigger (SPEC §9 X1). PANT-14_low_stock.sql tests the trigger's rules;
-- this file is the §9 table: both modules on, pantry only, no list, and the partial unique index on its own.
-- Quantities move through pantry_movement, as a member's synced client does (members cannot write quantity).
begin;
create extension if not exists pgtap with schema extensions;
select plan(19);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000b1', 'b1@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000b1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('test.groceries', (select id::text from public.shopping_list
  where household_id = current_setting('test.home')::uuid and name = 'Groceries'), true);

-- A newer list, so "oldest" has something to be told from
select lives_ok($$insert into public.shopping_list (household_id, name, created_at)
  values (current_setting('test.home')::uuid, 'Later', now() + interval '1 day')$$, 'X1: a newer list exists');

-- Both modules on. Eggs: 4 in stock, a low line of 2
select lives_ok($$insert into public.pantry_item (id, household_id, name)
  values ('00000000-0000-0000-0000-00000000b001', current_setting('test.home')::uuid, 'Eggs')$$, 'X1: insert Eggs');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000b001', 3, 'restocked')$$, 'X1: Eggs are restocked to 4');
select lives_ok($$update public.pantry_item set low_threshold = 2
  where id = '00000000-0000-0000-0000-00000000b001'$$, 'X1: Eggs get a low line of 2');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000b001'),
  0, 'X1: no line while the quantity is above the low line');

-- AC1: the crossing puts one line in the oldest eligible list, with source pantry and the item's id
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000b001', -2, 'used')$$,
  'X1: AC1 Eggs fall from 4 to 2, onto the line');
select results_eq($$select l.name, l.source, l.checked, l.list_id = current_setting('test.groceries')::uuid
  from public.list_item l where l.pantry_item_id = '00000000-0000-0000-0000-00000000b001'$$,
  $$values ('Eggs'::text, 'pantry'::text, false, true)$$,
  'X1: AC1 one open pantry line is in the oldest list');

-- AC2: crossing again with the line open keeps one line
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000b001', 3, 'restocked'),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000b001', -3, 'used')$$,
  'X1: AC2 Eggs rise to 5 and fall to 2 again');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000b001'
  and checked = false), 1, 'X1: AC2 still one open line');
-- The index itself refuses a second open pantry line for the item in the same list
select throws_ok($$insert into public.list_item (household_id, list_id, name, source, pantry_item_id)
  values (current_setting('test.home')::uuid, current_setting('test.groceries')::uuid, 'Eggs', 'pantry',
  '00000000-0000-0000-0000-00000000b001')$$, '23505', null, 'X1: AC2 the partial unique index refuses a duplicate open line');

-- AC3: pantry only (shopping off) inserts nothing, and the pantry write itself succeeds
select lives_ok($$update public.household set module_shopping = false
  where id = current_setting('test.home')::uuid$$, 'X1: AC3 shopping is switched off');
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold)
  values ('00000000-0000-0000-0000-00000000b002', current_setting('test.home')::uuid, 'Rice', 3)$$,
  'X1: AC3 insert Rice, under its line, with shopping off');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000b002'),
  0, 'X1: AC3 pantry only inserts no shopping line');
select lives_ok($$update public.household set module_shopping = true
  where id = current_setting('test.home')::uuid$$, 'X1: shopping is switched on again');

-- AC4: no list at all, the update still commits and no line exists
select lives_ok($$update public.shopping_list set archived_at = now()
  where household_id = current_setting('test.home')::uuid$$, 'X1: AC4 every list is archived');
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold)
  values ('00000000-0000-0000-0000-00000000b003', current_setting('test.home')::uuid, 'Salt', 2)$$,
  'X1: AC4 insert Salt, under its line');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000b003', 1, 'restocked')$$,
  'X1: AC4 the movement commits with no list');
select is((select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000b003'),
  2::numeric, 'X1: AC4 the quantity change was kept (1, restocked by 1)');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000b003'),
  0, 'X1: AC4 no line exists');

select * from finish();
rollback;
