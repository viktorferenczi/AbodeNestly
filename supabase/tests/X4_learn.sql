-- X4-db: the list_item_learn trigger (SPEC §9 X4). SHOP-06_order.sql tests the table; this tests what writes it.
begin;
create extension if not exists pgtap with schema extensions;
select plan(18);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000c1', 'c1@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000c1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('test.groceries', (select id::text from public.shopping_list
  where household_id = current_setting('test.home')::uuid and name = 'Groceries'), true);
select set_config('test.store', gen_random_uuid()::text, true);
select set_config('test.plain', gen_random_uuid()::text, true);

select lives_ok($$insert into public.store (id, household_id, name)
  values (current_setting('test.store')::uuid, current_setting('test.home')::uuid, 'Lidl')$$, 'X4: a store exists');
select lives_ok($$update public.shopping_list set store_id = current_setting('test.store')::uuid
  where id = current_setting('test.groceries')::uuid$$, 'X4: Groceries is a trip to that store');
select lives_ok($$insert into public.list_item (id, household_id, list_id, name) values
  ('00000000-0000-0000-0000-00000000c001', current_setting('test.home')::uuid, current_setting('test.groceries')::uuid, 'milk'),
  ('00000000-0000-0000-0000-00000000c002', current_setting('test.home')::uuid, current_setting('test.groceries')::uuid, 'bread')$$,
  'X4: two unchecked lines');

-- AC1: the first check-off is position 0, the second is 1, each with one sample
select lives_ok($$update public.list_item set checked = true where id = '00000000-0000-0000-0000-00000000c001'$$, 'X4: milk checked');
select lives_ok($$update public.list_item set checked = true where id = '00000000-0000-0000-0000-00000000c002'$$, 'X4: bread checked');
select results_eq($$select name_key, mean_position, samples from public.store_item_order
  where store_id = current_setting('test.store')::uuid order by name_key$$,
  $$values ('bread'::text, 1::numeric, 1), ('milk'::text, 0::numeric, 1)$$,
  'X4: AC1 each name_key has its position and one sample');

-- AC3: another column changing on a checked row does not learn again
select lives_ok($$update public.list_item set note = 'oat' where id = '00000000-0000-0000-0000-00000000c001'$$, 'X4: AC3 note edited');
select is((select samples from public.store_item_order
  where store_id = current_setting('test.store')::uuid and name_key = 'milk'), 1,
  'X4: AC3 samples did not change');

-- AC1: unchecking and checking milk again, now behind bread, averages 0 and 1
select lives_ok($$update public.list_item set checked = false where id = '00000000-0000-0000-0000-00000000c001'$$, 'X4: milk unchecked');
select lives_ok($$update public.list_item set checked = true where id = '00000000-0000-0000-0000-00000000c001'$$, 'X4: milk checked again');
select results_eq($$select mean_position, samples from public.store_item_order
  where store_id = current_setting('test.store')::uuid and name_key = 'milk'$$,
  $$values (0.5::numeric, 2)$$, 'X4: AC1 the running mean moves and samples increases');

-- A soft-deleted row teaches nothing
select lives_ok($$insert into public.list_item (id, household_id, list_id, name)
  values ('00000000-0000-0000-0000-00000000c004', current_setting('test.home')::uuid, current_setting('test.groceries')::uuid, 'cheese')$$,
  'X4: a line that is about to be deleted');
select lives_ok($$update public.list_item set deleted_at = now(), checked = true
  where id = '00000000-0000-0000-0000-00000000c004'$$, 'X4: it is checked and deleted in one write');
select is((select count(*)::int from public.store_item_order where name_key = 'cheese'), 0,
  'X4: a soft-deleted line teaches no order');

-- AC2: a list without a store writes nothing
select lives_ok($$insert into public.shopping_list (id, household_id, name)
  values (current_setting('test.plain')::uuid, current_setting('test.home')::uuid, 'Plain')$$, 'X4: a list without a store');
select lives_ok($$insert into public.list_item (id, household_id, list_id, name)
  values ('00000000-0000-0000-0000-00000000c003', current_setting('test.home')::uuid, current_setting('test.plain')::uuid, 'eggs')$$,
  'X4: AC2 a line on it');
select lives_ok($$update public.list_item set checked = true where id = '00000000-0000-0000-0000-00000000c003'$$, 'X4: AC2 eggs checked');
select is((select count(*)::int from public.store_item_order where name_key = 'eggs'), 0,
  'X4: AC2 no store, no order row');

select * from finish();
rollback;
