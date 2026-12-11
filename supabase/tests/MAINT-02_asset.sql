-- MAINT-02-db: asset rows written directly by a member as a synced client does.
begin;
create extension if not exists pgtap with schema extensions;
select plan(9);

insert into auth.users (id, email, aud, role) values
  ('00000000-0000-0000-0000-0000000000a1', 'a1@example.com', 'authenticated', 'authenticated'),
  ('00000000-0000-0000-0000-0000000000a2', 'a2@example.com', 'authenticated', 'authenticated');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);
select set_config('test.home', public.create_household('Home')::text, true);
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select set_config('test.cabin', public.create_household('Cabin')::text, true);

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated"}', true);

-- AC1: a member inserts an asset; the row is stored and qr_code is generated
select lives_ok($$insert into public.asset (household_id, name, kind, brand, model, serial, room, purchase_date, purchase_price, warranty_until, notes)
  values (current_setting('test.home')::uuid, 'Boiler', 'boiler', 'Vaillant', 'ecoTEC', 'SN-1', 'Cellar', '2024-03-01', 1899.90, '2029-03-01', 'Serviced yearly')$$,
  'MAINT-02: AC1 member inserts an asset');
select results_eq($$select name, kind, brand, model, serial, room, purchase_date, warranty_until, notes from public.asset
  where household_id = current_setting('test.home')::uuid$$,
  $$values ('Boiler'::text, 'boiler'::text, 'Vaillant'::text, 'ecoTEC'::text, 'SN-1'::text, 'Cellar'::text, date '2024-03-01', date '2029-03-01', 'Serviced yearly'::text)$$,
  'MAINT-02: AC1 the fields are stored');
select matches((select qr_code from public.asset where name = 'Boiler'), '^[0-9a-f]{16}$', 'MAINT-02: AC1 qr_code is generated');

-- Two assets get different codes
select lives_ok($$insert into public.asset (household_id, name) values (current_setting('test.home')::uuid, 'Fridge')$$,
  'MAINT-02: an asset needs only a name');
select isnt((select qr_code from public.asset where name = 'Fridge'), (select qr_code from public.asset where name = 'Boiler'),
  'MAINT-02: each asset has its own qr_code');

-- AC2: the purchase price is numeric when read
select is((select purchase_price from public.asset where name = 'Boiler'), 1899.90::numeric,
  'MAINT-02: AC2 purchase price is numeric');

-- AC3: a non-member sees nothing and cannot write into the household
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a2","role":"authenticated"}', true);
select is_empty($$select 1 from public.asset where household_id = current_setting('test.home')::uuid$$,
  'MAINT-02: AC3 non-member sees no assets of Home');
select throws_ok($$insert into public.asset (household_id, name)
  values (current_setting('test.home')::uuid, 'Intruder')$$, '42501', null,
  'MAINT-02: a non-member cannot insert into another household');
select is_empty($$with u as (update public.asset set name = 'Hijacked' returning 1) select * from u$$,
  'MAINT-02: AC3 non-member update matches 0 rows');

select * from finish();
rollback;
