-- PANT-13-db: unit_conversion rows written directly by a member as a synced client does, and what a
-- non-member can reach.
begin;
create extension if not exists pgtap with schema extensions;
select plan(18);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);
insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.cabin')::uuid, 'cup', 'ml', 240);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member inserts 1 kg = 1000 g; the factor is stored
select lives_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'kg', 'g', 1000)$$,
  'PANT-13: AC1 member inserts 1 kg = 1000 g');
select results_eq($$select from_unit, to_unit, factor from public.unit_conversion
  where household_id = current_setting('test.home')::uuid$$,
  $$values ('kg'::text, 'g'::text, 1000::numeric)$$, 'PANT-13: AC1 the factor is 1000');
select lives_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'g', 'kg', 0.001)$$,
  'PANT-13: AC1 the reverse pair is a separate row');
select is((select factor from public.unit_conversion where household_id = current_setting('test.home')::uuid
  and from_unit = 'g' and to_unit = 'kg'), 0.001::numeric, 'PANT-13: AC1 a fractional factor round-trips exactly');

-- AC2: the same pair twice is rejected by the primary key
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'kg', 'g', 999)$$,
  '23505', null, 'PANT-13: AC2 a duplicate pair is rejected by the primary key');
select is((select factor from public.unit_conversion where household_id = current_setting('test.home')::uuid
  and from_unit = 'kg' and to_unit = 'g'), 1000::numeric, 'PANT-13: AC2 the first factor is unchanged');

-- A member edits and removes a conversion
select lives_ok($$update public.unit_conversion set factor = 1001
  where household_id = current_setting('test.home')::uuid and from_unit = 'kg' and to_unit = 'g'$$,
  'PANT-13: a member edits the factor');
select is((select factor from public.unit_conversion where household_id = current_setting('test.home')::uuid
  and from_unit = 'kg' and to_unit = 'g'), 1001::numeric, 'PANT-13: the edited factor is stored');
select lives_ok($$delete from public.unit_conversion
  where household_id = current_setting('test.home')::uuid and from_unit = 'g' and to_unit = 'kg'$$,
  'PANT-13: a member deletes a conversion');
select is((select count(*)::int from public.unit_conversion where household_id = current_setting('test.home')::uuid),
  1, 'PANT-13: the deleted conversion is gone');

-- Bad rows
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'l', 'ml', 0)$$, '23514', null, 'PANT-13: a zero factor is rejected');
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'l', 'ml', -1)$$, '23514', null, 'PANT-13: a negative factor is rejected');
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'l', 'ml', 'NaN')$$, '23514', null, 'PANT-13: a NaN factor is rejected');
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, '  ', 'ml', 1000)$$, '23514', null, 'PANT-13: a blank unit is rejected');
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.home')::uuid, 'kg', 'kg', 1)$$, '23514', null, 'PANT-13: a unit to itself is rejected');

-- AC3: a non-member sees nothing, and cannot write to the household
select is((select count(*)::int from public.unit_conversion where household_id = current_setting('test.cabin')::uuid),
  0, 'PANT-13: AC3 a non-member sees nothing of another household''s conversions');
select throws_ok($$insert into public.unit_conversion (household_id, from_unit, to_unit, factor)
  values (current_setting('test.cabin')::uuid, 'l', 'ml', 1000)$$,
  '42501', null, 'PANT-13: AC3 a non-member cannot insert into another household');

-- The table is in the realtime publication
select ok(exists (select 1 from pg_publication_tables where pubname = 'supabase_realtime'
  and schemaname = 'public' and tablename = 'unit_conversion'), 'PANT-13: unit_conversion is published to Realtime');

select * from finish();
rollback;
