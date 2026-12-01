-- PANT-02-db: pantry_item written directly by a member as a synced client does. quantity is not
-- member-writable (column privileges); everything else is.
begin;
create extension if not exists pgtap with schema extensions;
select plan(26);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
-- Read while a2 is the caller: a1 cannot see Cabin's locations.
select set_config('test.cabin_fridge', (select id::text from public.location
  where household_id = current_setting('test.cabin')::uuid and kind = 'fridge'), true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.fridge', (select id::text from public.location
  where household_id = current_setting('test.home')::uuid and kind = 'fridge'), true);
-- category_id has a same-household FK since PANT-08-db, so use one of Home's default categories
select set_config('test.cat', (select id::text from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Dairy'), true);

-- AC1: a member inserts an item with every writable field; the row is stored and quantity is the default
select lives_ok($$insert into public.pantry_item
  (household_id, name, unit, location_id, category_id, added_at, expires_at, note)
  values (current_setting('test.home')::uuid, 'Milk', 'l', current_setting('test.fridge')::uuid,
          current_setting('test.cat')::uuid, '2026-11-01', '2026-12-01', 'whole')$$,
  'PANT-02: AC1 member inserts an item');
select results_eq($$select name, unit, location_id = current_setting('test.fridge')::uuid,
    category_id = current_setting('test.cat')::uuid, added_at, expires_at, note, quantity
  from public.pantry_item where household_id = current_setting('test.home')::uuid and name = 'Milk'$$,
  $$values ('Milk'::text, 'l'::text, true, true, '2026-11-01'::date, '2026-12-01'::date, 'whole'::text, 1::numeric)$$,
  'PANT-02: AC1 fields are stored and quantity stays at its default');

-- An item with only a name takes the column defaults
select lives_ok($$insert into public.pantry_item (household_id, name)
  values (current_setting('test.home')::uuid, 'Salt')$$,
  'PANT-02: an item with only a name is accepted');
select results_eq($$select quantity, auto_add, added_at = current_date, location_id is null, expires_at is null
  from public.pantry_item where household_id = current_setting('test.home')::uuid and name = 'Salt'$$,
  $$values (1::numeric, true, true, true, true)$$,
  'PANT-02: defaults are quantity 1, auto_add on, added today');

-- An insert that names quantity is rejected, so the default cannot be bypassed on insert
select throws_ok($$insert into public.pantry_item (household_id, name, quantity)
  values (current_setting('test.home')::uuid, 'Flour', 9)$$,
  '42501', null, 'PANT-02: AC1 an insert naming quantity is rejected');

-- AC2: a direct quantity update is rejected and the value is unchanged
select throws_ok($$update public.pantry_item set quantity = 5
  where household_id = current_setting('test.home')::uuid and name = 'Milk'$$,
  '42501', null, 'PANT-02: AC2 direct quantity update is rejected');
select is((select quantity from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Milk'), 1::numeric,
  'PANT-02: AC2 quantity is still 1');

-- AC2 contrast: every other field is a member write, and sync_seq moves forward
select set_config('test.seq', (select sync_seq::text from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Milk'), true);
select lives_ok($$update public.pantry_item set name = 'Oat milk', note = 'barista', expires_at = '2026-12-15'
  where household_id = current_setting('test.home')::uuid and name = 'Milk'$$,
  'PANT-02: AC2 member updates name, note and expires_at');
select results_eq($$select name, note, expires_at, quantity from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Oat milk'$$,
  $$values ('Oat milk'::text, 'barista'::text, '2026-12-15'::date, 1::numeric)$$,
  'PANT-02: AC2 updated fields are stored');
select lives_ok($$update public.pantry_item set deleted_at = now()
  where household_id = current_setting('test.home')::uuid and name = 'Oat milk'$$,
  'PANT-02: AC2 member soft-deletes an item');
select ok((select deleted_at is not null from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Oat milk'),
  'PANT-02: AC2 deleted_at is stored');
select cmp_ok((select sync_seq from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Oat milk'), '>',
  current_setting('test.seq')::bigint, 'PANT-02: sync_seq increases on update');

-- Constraints
select throws_ok($$insert into public.pantry_item (household_id, name)
  values (current_setting('test.home')::uuid, '   ')$$,
  '23514', null, 'PANT-02: a blank name is rejected');
select throws_ok($$insert into public.pantry_item (household_id, name, location_id)
  values (current_setting('test.home')::uuid, 'Stray', current_setting('test.cabin_fridge')::uuid)$$,
  '23503', null, 'PANT-02: a location of another household is rejected');

-- Deleting a location clears location_id and keeps the item (checked below as the table owner)
select lives_ok($$insert into public.location (household_id, name, kind)
  values (current_setting('test.home')::uuid, 'Temp shelf', 'other')$$,
  'PANT-02: member inserts a location to delete later');
select lives_ok($$insert into public.pantry_item (household_id, name, location_id)
  select household_id, 'Shelf item', id from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Temp shelf'$$,
  'PANT-02: member inserts an item in that location');

-- AC3: a non-member sees nothing and cannot write
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.pantry_item where household_id = current_setting('test.home')::uuid$$,
  'PANT-02: AC3 non-member sees no items of Home');
select throws_ok($$insert into public.pantry_item (household_id, name)
  values (current_setting('test.home')::uuid, 'Intruder')$$,
  '42501', null, 'PANT-02: AC3 non-member cannot insert into another household');
select is_empty($$update public.pantry_item set name = 'Hacked'
  where household_id = current_setting('test.home')::uuid returning 1$$,
  'PANT-02: AC3 non-member update changes 0 rows');
reset role;

select lives_ok($$delete from public.location
  where household_id = current_setting('test.home')::uuid and name = 'Temp shelf'$$,
  'PANT-02: deleting a location succeeds');
select ok((select location_id is null from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Shelf item'),
  'PANT-02: deleting a location clears location_id on its items');

select ok(exists (select 1 from pg_constraint
  where conrelid = 'public.pantry_item'::regclass and conname = 'pantry_item_id_household_uk' and contype = 'u'),
  'PANT-02: pantry_item has a unique (id, household_id) key');
select ok(exists (select 1 from pg_constraint
  where conrelid = 'public.list_item'::regclass and conname = 'list_item_pantry_fk' and contype = 'f'),
  'PANT-02: list_item.pantry_item_id has its foreign key');
select ok(exists (select 1 from pg_publication_tables
  where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'pantry_item'),
  'PANT-02: pantry_item is in the realtime publication');
select ok(not has_column_privilege('authenticated', 'public.pantry_item', 'quantity', 'update')
  and not has_column_privilege('authenticated', 'public.pantry_item', 'quantity', 'insert'),
  'PANT-02: authenticated has no insert or update privilege on quantity');
select ok(has_column_privilege('authenticated', 'public.pantry_item', 'name', 'update')
  and has_column_privilege('authenticated', 'public.pantry_item', 'name', 'insert'),
  'PANT-02: authenticated can insert and update name');

select * from finish();
rollback;
