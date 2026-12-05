-- PANT-14-db: X1, a pantry item that falls to its low line is put on the shopping list once. Quantities move
-- through pantry_movement, as a member's synced client does (members cannot write quantity).
begin;
create extension if not exists pgtap with schema extensions;
select plan(37);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('test.groceries', (select id::text from public.shopping_list
  where household_id = current_setting('test.home')::uuid and name = 'Groceries'), true);

-- Milk: 5 in stock, a low line of 2
select lives_ok($$insert into public.pantry_item (id, household_id, name)
  values ('00000000-0000-0000-0000-00000000a001', current_setting('test.home')::uuid, 'Milk')$$, 'PANT-14: insert Milk');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 4, 'restocked')$$, 'PANT-14: Milk is restocked to 5');
select lives_ok($$update public.pantry_item set low_threshold = 2
  where id = '00000000-0000-0000-0000-00000000a001'$$, 'PANT-14: Milk gets a low line of 2');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a001'),
  0, 'PANT-14: no line while the quantity is above the low line');

-- AC1: the quantity crosses from above the line to at it
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', -3, 'used')$$,
  'PANT-14: AC1 Milk falls from 5 to 2, onto its low line');
select results_eq($$select l.name, l.quantity, l.checked, l.source, l.list_id = current_setting('test.groceries')::uuid
  from public.list_item l where l.pantry_item_id = '00000000-0000-0000-0000-00000000a001'$$,
  $$values ('Milk'::text, 2::numeric, false, 'pantry'::text, true)$$,
  'PANT-14: AC1 one open pantry line is in the Groceries list');

-- AC2: already low, so a further change adds nothing
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', -1, 'used')$$,
  'PANT-14: AC2 Milk falls again to 1');
select lives_ok($$update public.pantry_item set low_threshold = 3
  where id = '00000000-0000-0000-0000-00000000a001'$$, 'PANT-14: AC2 a threshold edit while still low');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a001'),
  1, 'PANT-14: AC2 still one line');

-- A repeat crossing with the line still open is kept as one by the partial unique index
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 5, 'restocked'),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', -5, 'used')$$,
  'PANT-14: Milk is restocked and falls again with its line open');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a001'),
  1, 'PANT-14: AC2 the open line stays one');

-- Once the line is checked off, the next crossing adds a new one
update public.list_item set checked = true where pantry_item_id = '00000000-0000-0000-0000-00000000a001';
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 5, 'restocked'),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', -5, 'used')$$,
  'PANT-14: Milk is restocked and falls again after the check-off');
select results_eq($$select checked, count(*)::int from public.list_item
  where pantry_item_id = '00000000-0000-0000-0000-00000000a001' group by checked order by checked$$,
  $$values (false, 1), (true, 1)$$, 'PANT-14: a checked-off line does not block a new open one');

-- AC3: auto-add off, no threshold, shopping off: nothing is inserted
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold, auto_add)
  values ('00000000-0000-0000-0000-00000000a002', current_setting('test.home')::uuid, 'Rice', 5, false)$$,
  'PANT-14: AC3 insert Rice with auto-add off, already under its line');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a002', -1, 'used')$$,
  'PANT-14: AC3 Rice quantity changes');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a002'),
  0, 'PANT-14: AC3 auto-add off inserts nothing');

select lives_ok($$insert into public.pantry_item (id, household_id, name)
  values ('00000000-0000-0000-0000-00000000a003', current_setting('test.home')::uuid, 'Salt')$$, 'PANT-14: AC3 insert Salt with no threshold');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a003', -1, 'used')$$,
  'PANT-14: AC3 Salt falls to 0');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a003'),
  0, 'PANT-14: AC3 a null threshold inserts nothing');

select lives_ok($$update public.household set module_shopping = false
  where id = current_setting('test.home')::uuid$$, 'PANT-14: AC3 shopping is switched off');
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold)
  values ('00000000-0000-0000-0000-00000000a004', current_setting('test.home')::uuid, 'Oats', 3)$$,
  'PANT-14: AC3 insert Oats, under its line, with shopping off');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a004'),
  0, 'PANT-14: AC3 shopping off inserts nothing');
select lives_ok($$update public.household set module_shopping = true
  where id = current_setting('test.home')::uuid$$, 'PANT-14: shopping is switched on again');

-- AC4: no eligible list, the statement still succeeds and nothing is inserted
select lives_ok($$update public.shopping_list set archived_at = now()
  where id = current_setting('test.groceries')::uuid$$, 'PANT-14: AC4 the only list is archived');
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold)
  values ('00000000-0000-0000-0000-00000000a005', current_setting('test.home')::uuid, 'Tea', 3)$$,
  'PANT-14: AC4 Tea is inserted under its line and the statement succeeds');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a005'),
  0, 'PANT-14: AC4 no list means no line');
select lives_ok($$insert into public.shopping_list (household_id, name, is_template)
  values (current_setting('test.home')::uuid, 'Weekly basics', true)$$, 'PANT-14: AC4 a template list is added');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a005', 5, 'restocked'),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a005', -5, 'used')$$,
  'PANT-14: AC4 Tea crosses with only an archived list and a template');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a005'),
  0, 'PANT-14: AC4 an archived list and a template are not eligible');

-- The oldest eligible list takes the line
select lives_ok($$update public.shopping_list set archived_at = null
  where id = current_setting('test.groceries')::uuid$$, 'PANT-14: Groceries is restored');
-- created_at is set outright: every row of this transaction would otherwise share one now()
select lives_ok($$insert into public.shopping_list (household_id, name, created_at)
  values (current_setting('test.home')::uuid, 'Later', now() + interval '1 day')$$, 'PANT-14: a newer list is added');
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a005', 5, 'restocked'),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a005', -5, 'used')$$,
  'PANT-14: Tea crosses again');
select is((select list_id from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a005'),
  current_setting('test.groceries')::uuid, 'PANT-14: the line goes to the oldest eligible list');

-- A new item that is already low is put on the list; so is a threshold raised over the quantity
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold)
  values ('00000000-0000-0000-0000-00000000a006', current_setting('test.home')::uuid, 'Eggs', 3)$$,
  'PANT-14: insert Eggs, already under its line');
select is((select count(*)::int from public.list_item where pantry_item_id = '00000000-0000-0000-0000-00000000a006'),
  1, 'PANT-14: a new item that is already low is listed');

-- A member of Cabin gets the line in Cabin's own list, not Home's
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select lives_ok($$insert into public.pantry_item (id, household_id, name, low_threshold)
  values ('00000000-0000-0000-0000-00000000c001', current_setting('test.cabin')::uuid, 'Coffee', 3)$$,
  'PANT-14: Cabin inserts Coffee under its line');
select is((select s.household_id from public.list_item l join public.shopping_list s on s.id = l.list_id
  where l.pantry_item_id = '00000000-0000-0000-0000-00000000c001'), current_setting('test.cabin')::uuid,
  'PANT-14: the line is in Cabin''s list');

select * from finish();
rollback;
