-- MAINT-06-db: a member corrects or soft-deletes a log row. No migration: the update and delete policies that
-- setup_scoped created for maint_log in MAINT-05-db already cover this story, so the test pins that behaviour.
begin;
create extension if not exists pgtap with schema extensions;
select plan(7);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
insert into public.maint_log (id, household_id, done_at, done_by, cost, notes) values
  ('10000000-0000-0000-0000-000000000001', current_setting('test.home')::uuid, '2026-12-01',
   '00000000-0000-0000-0000-0000000000a1', 100, 'Replaced the filter'),
  ('10000000-0000-0000-0000-000000000002', current_setting('test.home')::uuid, '2026-12-02', null, 50, 'Cleaned gutters');

-- AC1: a member changes the cost and the new numeric cost is stored
select lives_ok($$update public.maint_log set cost = 129.99, notes = 'Replaced the filter (second quote)'
  where id = '10000000-0000-0000-0000-000000000001'$$, 'MAINT-06: AC1 member updates a log');
select results_eq($$select cost, notes from public.maint_log where id = '10000000-0000-0000-0000-000000000001'$$,
  $$values (129.99::numeric, 'Replaced the filter (second quote)'::text)$$, 'MAINT-06: AC1 the new numeric cost is stored');
select ok((select updated_at >= created_at and sync_seq is not null from public.maint_log
  where id = '10000000-0000-0000-0000-000000000001'), 'MAINT-06: an edit keeps the sync columns');

-- AC2: a soft delete sets deleted_at and the row remains until purge
select lives_ok($$update public.maint_log set deleted_at = now() where id = '10000000-0000-0000-0000-000000000002'$$,
  'MAINT-06: AC2 member soft-deletes a log');
select is((select count(*)::int from public.maint_log
  where id = '10000000-0000-0000-0000-000000000002' and deleted_at is not null), 1,
  'MAINT-06: AC2 the row remains with deleted_at set');

-- AC3: a non-member cannot update or soft-delete the log (RLS hides the row, so nothing changes)
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select lives_ok($$update public.maint_log set cost = 1, deleted_at = now()
  where id = '10000000-0000-0000-0000-000000000001'$$, 'MAINT-06: AC3 the non-member update runs but matches no row');
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select results_eq($$select cost, deleted_at is null from public.maint_log where id = '10000000-0000-0000-0000-000000000001'$$,
  $$values (129.99::numeric, true)$$, 'MAINT-06: AC3 the non-member update changed nothing');

select * from finish();
rollback;
