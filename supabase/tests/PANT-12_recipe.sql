-- PANT-12-db: recipe and recipe_ingredient rows written directly by a member as a synced client does, household
-- isolation, the generated name_key and the same-household FK from an ingredient to its recipe.
begin;
create extension if not exists pgtap with schema extensions;
select plan(24);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
select set_config('test.cabin_recipe', gen_random_uuid()::text, true);
insert into public.recipe (id, household_id, name, instructions)
  values (current_setting('test.cabin_recipe')::uuid, current_setting('test.cabin')::uuid, 'Cabin stew', 'Simmer');
insert into public.recipe_ingredient (household_id, recipe_id, name, quantity, unit)
  values (current_setting('test.cabin')::uuid, current_setting('test.cabin_recipe')::uuid, 'Beans', 2, 'tins');

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.pasta', gen_random_uuid()::text, true);

-- AC1: a member inserts a recipe and an ingredient; both rows are stored
select lives_ok($$insert into public.recipe (id, household_id, name, instructions)
  values (current_setting('test.pasta')::uuid, current_setting('test.home')::uuid, 'Pasta', 'Boil it')$$,
  'PANT-12: AC1 member inserts a recipe');
select lives_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name, quantity, unit)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, 'Spaghetti', 500, 'g')$$,
  'PANT-12: AC1 member inserts an ingredient');
select results_eq($$select name, instructions from public.recipe where id = current_setting('test.pasta')::uuid$$,
  $$values ('Pasta'::text, 'Boil it'::text)$$, 'PANT-12: AC1 the recipe is stored');
select results_eq($$select name, quantity, unit from public.recipe_ingredient
  where recipe_id = current_setting('test.pasta')::uuid$$,
  $$values ('Spaghetti'::text, 500::numeric, 'g'::text)$$, 'PANT-12: AC1 the ingredient is stored');

-- An ingredient needs no amount ("salt")
select lives_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, 'Salt')$$,
  'PANT-12: an ingredient without quantity or unit is accepted');

-- AC3: name_key is the normalised form of the name
select lives_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, '  Olive   OIL ')$$,
  'PANT-12: AC3 member inserts a name with extra spaces and capitals');
select is((select name_key from public.recipe_ingredient
  where recipe_id = current_setting('test.pasta')::uuid and name = '  Olive   OIL '),
  'olive oil', 'PANT-12: AC3 name_key is lower case, trimmed and collapsed');
select is((select name from public.recipe_ingredient
  where recipe_id = current_setting('test.pasta')::uuid and name_key = 'olive oil'),
  '  Olive   OIL ', 'PANT-12: AC3 name keeps what the member typed');

-- AC2: a non-member sees nothing, another household's rows included
select is((select count(*)::int from public.recipe where household_id = current_setting('test.cabin')::uuid),
  0, 'PANT-12: AC2 a member of Home sees none of Cabin''s recipes');
select is((select count(*)::int from public.recipe_ingredient where household_id = current_setting('test.cabin')::uuid),
  0, 'PANT-12: AC2 a member of Home sees none of Cabin''s ingredients');
select throws_ok($$insert into public.recipe (household_id, name)
  values (current_setting('test.cabin')::uuid, 'Intruder')$$,
  '42501', null, 'PANT-12: AC2 a non-member cannot insert a recipe into Cabin');
select throws_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name)
  values (current_setting('test.cabin')::uuid, current_setting('test.cabin_recipe')::uuid, 'Intruder')$$,
  '42501', null, 'PANT-12: AC2 a non-member cannot insert an ingredient into Cabin');

-- Same-household FK: an ingredient cannot hang off another household's recipe
select throws_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name)
  values (current_setting('test.home')::uuid, current_setting('test.cabin_recipe')::uuid, 'Beans')$$,
  '23503', null, 'PANT-12: an ingredient cannot use another household''s recipe');
select throws_ok($$update public.recipe_ingredient set recipe_id = current_setting('test.cabin_recipe')::uuid
  where recipe_id = current_setting('test.pasta')::uuid and name = 'Salt'$$,
  '23503', null, 'PANT-12: an ingredient cannot be moved to another household''s recipe');

-- Blank names and non-positive quantities are rejected
select throws_ok($$insert into public.recipe (household_id, name)
  values (current_setting('test.home')::uuid, '   ')$$,
  '23514', null, 'PANT-12: a blank recipe name is rejected');
select throws_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, ' ')$$,
  '23514', null, 'PANT-12: a blank ingredient name is rejected');
select throws_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name, quantity)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, 'Zero', 0)$$,
  '23514', null, 'PANT-12: a zero quantity is rejected');
select throws_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name, quantity)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, 'Negative', -1)$$,
  '23514', null, 'PANT-12: a negative quantity is rejected');
select throws_ok($$insert into public.recipe_ingredient (household_id, recipe_id, name, quantity)
  values (current_setting('test.home')::uuid, current_setting('test.pasta')::uuid, 'Not a number', 'NaN')$$,
  '23514', null, 'PANT-12: a NaN quantity is rejected');

-- Edits and soft deletes are member writes; sync_seq moves forward on update
select set_config('test.seq', (select sync_seq::text from public.recipe where id = current_setting('test.pasta')::uuid), true);
select lives_ok($$update public.recipe set name = 'Spaghetti', instructions = null
  where id = current_setting('test.pasta')::uuid$$, 'PANT-12: member edits a recipe');
select cmp_ok((select sync_seq from public.recipe where id = current_setting('test.pasta')::uuid), '>',
  current_setting('test.seq')::bigint, 'PANT-12: sync_seq increases on update');
select lives_ok($$update public.recipe_ingredient set deleted_at = now()
  where recipe_id = current_setting('test.pasta')::uuid and name = 'Salt'$$,
  'PANT-12: member soft-deletes an ingredient');

-- Hard-deleting a recipe (a household purge, never a member) takes its ingredients with it
reset role;
delete from public.recipe where id = current_setting('test.pasta')::uuid;
select is((select count(*)::int from public.recipe_ingredient where recipe_id = current_setting('test.pasta')::uuid),
  0, 'PANT-12: deleting a recipe deletes its ingredients');

-- Both tables are household scoped with the sync trigger and RLS on
select ok((select bool_and(relrowsecurity) from pg_class
  where oid in ('public.recipe'::regclass, 'public.recipe_ingredient'::regclass)),
  'PANT-12: row level security is on for both tables');

select * from finish();
rollback;
