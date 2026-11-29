-- X5-db: pantry_movement applies its delta to pantry_item.quantity, and members can only append movements.
begin;
create extension if not exists pgtap with schema extensions;
select plan(27);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
-- Cabin's own item, created by a2; a1 cannot see it but knows its id for the cross-household test
select lives_ok($$insert into public.pantry_item (id, household_id, name)
  values ('00000000-0000-0000-0000-00000000c001', current_setting('test.cabin')::uuid, 'Tea')$$,
  'X5: a2 inserts Cabin item Tea');

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select lives_ok($$insert into public.pantry_item (id, household_id, name)
  values ('00000000-0000-0000-0000-00000000a001', current_setting('test.home')::uuid, 'Rice')$$,
  'X5: a1 inserts Home item Rice (quantity starts at 1)');

-- A quantity of 4 needs a +3 movement first
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 3, 'restocked')$$,
  'X5: a1 inserts a +3 restocked movement');
select is((select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000a001'),
  4::numeric, 'X5: quantity is 4 after +3');

-- AC1: -1 on a quantity of 4 gives 3, and the item's sync_seq moves so clients pull the new quantity
select set_config('test.seq', (select sync_seq::text from public.pantry_item
  where id = '00000000-0000-0000-0000-00000000a001'), true);
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', -1, 'used')$$,
  'X5: AC1 a1 inserts a -1 used movement');
select is((select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000a001'),
  3::numeric, 'X5: AC1 quantity is 3');
select cmp_ok((select sync_seq from public.pantry_item where id = '00000000-0000-0000-0000-00000000a001'),
  '>', current_setting('test.seq')::bigint, 'X5: the applied movement bumps pantry_item.sync_seq');

-- AC2: two movements in one transaction both count
select lives_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason) values
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 2, 'restocked'),
  (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', -0.5, 'used')$$,
  'X5: AC2 two movements inserted together');
select results_eq($$select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000a001'$$,
  $$values (4.5::numeric)$$, 'X5: AC2 quantity includes both deltas');

-- AC3: a direct quantity update is still rejected and the value is unchanged
select throws_ok($$update public.pantry_item set quantity = 9
  where id = '00000000-0000-0000-0000-00000000a001'$$,
  '42501', null, 'X5: AC3 direct quantity update is rejected');
select results_eq($$select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000a001'$$,
  $$values (4.5::numeric)$$, 'X5: AC3 quantity is unchanged');

-- actor_id is the caller, set by the server; a client cannot name it
select results_eq($$select count(*)::int, count(*) filter
    (where actor_id = '00000000-0000-0000-0000-0000000000a1')::int
  from public.pantry_movement where pantry_item_id = '00000000-0000-0000-0000-00000000a001'$$,
  $$values (4, 4)$$, 'X5: actor_id is a1 on every movement');
select throws_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason, actor_id)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 1, 'added',
          '00000000-0000-0000-0000-0000000000a2')$$,
  '42501', null, 'X5: an insert naming actor_id is rejected');

-- Append-only for members
select throws_ok($$update public.pantry_movement set delta = 100
  where pantry_item_id = '00000000-0000-0000-0000-00000000a001'$$,
  '42501', null, 'X5: a member cannot update a movement');
select throws_ok($$delete from public.pantry_movement
  where pantry_item_id = '00000000-0000-0000-0000-00000000a001'$$,
  '42501', null, 'X5: a member cannot delete a movement');

-- Constraints
select throws_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 0, 'adjusted')$$,
  '23514', null, 'X5: a zero delta is rejected');
select throws_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 'NaN', 'adjusted')$$,
  '23514', null, 'X5: a NaN delta is rejected');
select throws_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 1, 'eaten')$$,
  '23514', null, 'X5: an unknown reason is rejected');

-- Cross-household: Home's household_id with Cabin's item breaks the composite FK
select throws_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000c001', 5, 'added')$$,
  '23503', null, 'X5: a movement cannot pair Home with a Cabin item');

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select results_eq($$select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000c001'$$,
  $$values (1::numeric)$$, 'X5: Cabin quantity is unchanged');
select is_empty($$select 1 from public.pantry_movement where household_id = current_setting('test.home')::uuid$$,
  'X5: a2 sees no Home movements');
select throws_ok($$insert into public.pantry_movement (household_id, pantry_item_id, delta, reason)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000a001', 5, 'added')$$,
  '42501', null, 'X5: a2 cannot insert a movement into Home');
select results_eq($$select quantity from public.pantry_item where id = '00000000-0000-0000-0000-00000000c001'$$,
  $$values (1::numeric)$$, 'X5: Cabin quantity is still 1 after a2 rejected attempts');
reset role;

select ok(exists (select 1 from pg_publication_tables
  where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'pantry_movement'),
  'X5: pantry_movement is in the realtime publication');
select ok(has_column_privilege('authenticated', 'public.pantry_movement', 'delta', 'insert')
  and not has_column_privilege('authenticated', 'public.pantry_movement', 'actor_id', 'insert')
  and not has_table_privilege('authenticated', 'public.pantry_movement', 'update')
  and not has_table_privilege('authenticated', 'public.pantry_movement', 'delete'),
  'X5: authenticated may insert delta but not actor_id, and has no update or delete');

-- Deleting the item as the table owner cascades to its movements
select lives_ok($$delete from public.pantry_item where id = '00000000-0000-0000-0000-00000000a001'$$,
  'X5: the table owner hard-deletes the item');
select is_empty($$select 1 from public.pantry_movement where pantry_item_id = '00000000-0000-0000-0000-00000000a001'$$,
  'X5: the item''s movements are deleted with it');

select * from finish();
rollback;
