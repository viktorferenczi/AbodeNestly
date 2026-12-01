-- PANT-08-db: category rows written directly by a member as a synced client does, the same-household FK
-- from pantry_item, and the default categories create_household seeds.
begin;
create extension if not exists pgtap with schema extensions;
select plan(31);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
-- Read while a2 is the caller: a1 cannot see Cabin's categories.
select set_config('test.cabin_dairy', (select id::text from public.category
  where household_id = current_setting('test.cabin')::uuid and name = 'Dairy'), true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- Defaults: create_household seeds the 10 default categories with their shelf days
select is((select count(*)::int from public.category where household_id = current_setting('test.home')::uuid),
  10, 'PANT-08: create_household seeds 10 categories');
select results_eq($$select name, default_shelf_days from public.category
  where household_id = current_setting('test.home')::uuid and name in ('Bakery', 'Dairy', 'Drinks',
    'Dry goods', 'Fish', 'Frozen', 'Fruit & veg', 'Meat', 'Other', 'Tins & jars') order by name collate "C"$$,
  $$values ('Bakery'::text, 4), ('Dairy', 7), ('Drinks', null), ('Dry goods', null), ('Fish', 2),
    ('Frozen', 90), ('Fruit & veg', 5), ('Meat', 3), ('Other', null), ('Tins & jars', null)$$,
  'PANT-08: the default categories carry the stated shelf days');
select is((select count(*)::int from public.category where household_id = current_setting('test.cabin')::uuid),
  0, 'PANT-08: another household''s categories are not visible to a member of Home');

-- AC1: a member inserts a category with 7 shelf days; the row is stored
select lives_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Leftovers', 7)$$,
  'PANT-08: AC1 member inserts a category with 7 shelf days');
select results_eq($$select name, default_shelf_days from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Leftovers'$$,
  $$values ('Leftovers'::text, 7)$$, 'PANT-08: AC1 name and shelf days are stored');

-- AC1: updates and soft deletes are member writes too
select lives_ok($$update public.category set name = 'Leftover meals', default_shelf_days = 4
  where household_id = current_setting('test.home')::uuid and name = 'Leftovers'$$,
  'PANT-08: AC1 member edits a category');
select lives_ok($$update public.category set deleted_at = now()
  where household_id = current_setting('test.home')::uuid and name = 'Leftover meals'$$,
  'PANT-08: AC1 member soft-deletes a category');
select ok((select deleted_at is not null from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Leftover meals'),
  'PANT-08: AC1 deleted_at is stored');

-- AC2: a null shelf-days value is stored, so no expiry can be suggested from it
select lives_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Spices', null)$$,
  'PANT-08: AC2 member inserts a category with null shelf days');
select results_eq($$select name, default_shelf_days is null from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Spices'$$,
  $$values ('Spices'::text, true)$$, 'PANT-08: AC2 null shelf days are stored');
select lives_ok($$insert into public.category (household_id, name)
  values (current_setting('test.home')::uuid, 'No shelf column')$$,
  'PANT-08: AC2 a category without default_shelf_days is accepted');

-- Shelf days outside 1..3650 are rejected
select throws_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Zero', 0)$$,
  '23514', null, 'PANT-08: 0 shelf days is rejected');
select throws_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Negative', -1)$$,
  '23514', null, 'PANT-08: negative shelf days are rejected');
select throws_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Forever', 3651)$$,
  '23514', null, 'PANT-08: more than 3650 shelf days is rejected');
select lives_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Longest', 3650)$$,
  'PANT-08: 3650 shelf days is accepted');
select throws_ok($$update public.category set default_shelf_days = 0
  where household_id = current_setting('test.home')::uuid and name = 'Dairy'$$,
  '23514', null, 'PANT-08: updating shelf days to 0 is rejected');

-- A blank name is rejected
select throws_ok($$insert into public.category (household_id, name)
  values (current_setting('test.home')::uuid, '   ')$$,
  '23514', null, 'PANT-08: a blank name is rejected');

-- sync_seq moves forward on update
select set_config('test.seq', (select sync_seq::text from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Dairy'), true);
update public.category set name = 'Dairy and eggs'
  where household_id = current_setting('test.home')::uuid and name = 'Dairy';
select cmp_ok((select sync_seq from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Dairy and eggs'), '>',
  current_setting('test.seq')::bigint, 'PANT-08: sync_seq increases on update');
update public.category set name = 'Dairy'
  where household_id = current_setting('test.home')::uuid and name = 'Dairy and eggs';

-- (id, household_id) is unique, so pantry_item can use a same-household composite FK
select ok(exists (select 1 from pg_constraint
  where conrelid = 'public.category'::regclass and conname = 'category_id_household_uk' and contype = 'u'),
  'PANT-08: category has a unique (id, household_id) key');

-- Same-household FK: an item cannot point at another household's category
select throws_ok($$insert into public.pantry_item (household_id, name, category_id)
  values (current_setting('test.home')::uuid, 'Cheese', current_setting('test.cabin_dairy')::uuid)$$,
  '23503', null, 'PANT-08: an item cannot use another household''s category');
select lives_ok($$insert into public.pantry_item (household_id, name, category_id)
  select household_id, 'Yoghurt', id from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Dairy'$$,
  'PANT-08: an item can use its own household''s category');
select throws_ok($$update public.pantry_item set category_id = current_setting('test.cabin_dairy')::uuid
  where household_id = current_setting('test.home')::uuid and name = 'Yoghurt'$$,
  '23503', null, 'PANT-08: an item cannot be moved to another household''s category');

-- Deleting a category clears category_id and keeps the item (household_id stays)
reset role;
delete from public.category
  where household_id = current_setting('test.home')::uuid and name = 'Dairy';
select results_eq($$select category_id is null, household_id = current_setting('test.home')::uuid, deleted_at is null
  from public.pantry_item
  where household_id = current_setting('test.home')::uuid and name = 'Yoghurt'$$,
  $$values (true, true, true)$$, 'PANT-08: deleting a category sets category_id to null and keeps the item');

-- Backfill: a household without categories gets the defaults, and repeating it adds nothing
insert into public.household (id, name, created_by)
  values ('00000000-0000-0000-0000-0000000000b1', 'Old house', '00000000-0000-0000-0000-0000000000a1');
select is((select count(*)::int from public.category where household_id = '00000000-0000-0000-0000-0000000000b1'),
  0, 'PANT-08: a household created without create_household has no categories');
create function pg_temp.backfill_categories() returns void language sql as $$
  insert into public.category(household_id, name, default_shelf_days)
  select h.id, d.name, d.days
  from public.household h
  cross join (values
    ('Dairy', 7), ('Meat', 3), ('Fish', 2), ('Fruit & veg', 5), ('Bakery', 4),
    ('Frozen', 90), ('Dry goods', null), ('Tins & jars', null), ('Drinks', null), ('Other', null)
  ) as d(name, days)
  where not exists (select 1 from public.category c where c.household_id = h.id)
$$;
select pg_temp.backfill_categories();
select is((select count(*)::int from public.category where household_id = '00000000-0000-0000-0000-0000000000b1'),
  10, 'PANT-08: the backfill gives a household without categories the 10 defaults');
select pg_temp.backfill_categories();
select is((select count(*)::int from public.category where household_id = '00000000-0000-0000-0000-0000000000b1'),
  10, 'PANT-08: a second backfill adds no duplicates');
select is((select count(*)::int from public.category where household_id = current_setting('test.home')::uuid
  and name = 'Meat'), 1, 'PANT-08: the backfill leaves a household that has categories alone');

-- AC3: a non-member sees nothing and cannot write
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.category where household_id = current_setting('test.home')::uuid$$,
  'PANT-08: AC3 non-member sees no categories of Home');
select throws_ok($$insert into public.category (household_id, name, default_shelf_days)
  values (current_setting('test.home')::uuid, 'Intruder', 5)$$,
  '42501', null, 'PANT-08: AC3 non-member cannot insert into another household');
select is_empty($$update public.category set name = 'Hacked'
  where household_id = current_setting('test.home')::uuid returning 1$$,
  'PANT-08: AC3 non-member update changes 0 rows');
reset role;

select ok(exists (select 1 from pg_publication_tables
  where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'category'),
  'PANT-08: category is in the realtime publication');

select * from finish();
rollback;
