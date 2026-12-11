-- MAINT-12-db: checklist templates. Global rows (household_id null) are readable, not writable; household rows are
-- written directly by a member as a synced client does.
begin;
create extension if not exists pgtap with schema extensions;
select plan(11);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

-- A global template and item, as a migration or seed script would write them (as the test superuser, not a member).
insert into public.checklist_template (id, household_id, name, season)
  values ('00000000-0000-0000-0000-00000000f001', null, 'Spring check', 'spring');
insert into public.checklist_template_item (id, household_id, template_id, title, rrule)
  values ('00000000-0000-0000-0000-00000000f101', null, '00000000-0000-0000-0000-00000000f001', 'Clean gutters', 'FREQ=YEARLY');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member reads a global template and its item
select is((select name from public.checklist_template where id = '00000000-0000-0000-0000-00000000f001'), 'Spring check',
  'MAINT-12: AC1 a member reads a global template');
select is((select title from public.checklist_template_item where id = '00000000-0000-0000-0000-00000000f101'), 'Clean gutters',
  'MAINT-12: AC1 a member reads a global item');

-- AC2: updating a global template matches no row, and inserting a global one is refused
select is_empty($$with u as (update public.checklist_template set name = 'Hijacked' where id = '00000000-0000-0000-0000-00000000f001' returning 1) select * from u$$,
  'MAINT-12: AC2 a global template cannot be updated');
select throws_ok($$insert into public.checklist_template (household_id, name) values (null, 'Mine')$$, '42501', null,
  'MAINT-12: AC2 a member cannot insert a global template');
select throws_ok($$insert into public.checklist_template_item (household_id, template_id, title)
  values (null, '00000000-0000-0000-0000-00000000f001', 'Sneaky')$$, '42501', null,
  'MAINT-12: AC2 a member cannot add an item to a global template');

-- AC3: a member inserts a template of their household and an item on it
select lives_ok($$insert into public.checklist_template (id, household_id, name, season)
  values ('00000000-0000-0000-0000-00000000f002', current_setting('test.home')::uuid, 'Autumn check', 'autumn')$$,
  'MAINT-12: AC3 member inserts a household template');
select lives_ok($$insert into public.checklist_template_item (household_id, template_id, title, rrule)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000f002', 'Bleed radiators', 'FREQ=YEARLY')$$,
  'MAINT-12: AC3 member inserts an item on it');
select results_eq($$select title, rrule from public.checklist_template_item where template_id = '00000000-0000-0000-0000-00000000f002'$$,
  $$values ('Bleed radiators'::text, 'FREQ=YEARLY'::text)$$, 'MAINT-12: AC3 the item is stored');

-- Another household's members see the global template but not Home's
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is((select count(*)::int from public.checklist_template where id = '00000000-0000-0000-0000-00000000f001'), 1,
  'MAINT-12: another household still reads the global template');
select is_empty($$select 1 from public.checklist_template where household_id = current_setting('test.home')::uuid$$,
  'MAINT-12: a non-member sees no templates of Home');
select throws_ok($$insert into public.checklist_template_item (household_id, template_id, title)
  values (current_setting('test.home')::uuid, '00000000-0000-0000-0000-00000000f002', 'Intruder')$$, '42501', null,
  'MAINT-12: a non-member cannot add an item to Home');

select * from finish();
rollback;
