-- PANT-13-db: unit_conversion, how the household turns one unit into another (1 kg = 1000 g). Created here,
-- following docs/schema.sql. The file is dated after the migrations already applied, so it sorts last (the
-- issue's 20261108120400 is older than them).
--
-- Additions to the baseline DDL:
--  * from_unit and to_unit must not be blank, as the other tables' names;
--  * from_unit <> to_unit: a unit converts to itself by definition, so a row for it means nothing;
--  * factor is positive and finite: zero or a negative factor, or NaN (which numeric sorts above every
--    number, so `> 0` alone lets it through), cannot convert a quantity.
-- The key is (household_id, from_unit, to_unit), so a pair is stored once (AC2) and the table has no id and
-- no deleted_at: a conversion is removed with a hard delete. Units are compared as written; the clients
-- normalise them (PANT-13 client stories).
-- Like location and category, the table keeps the table-level grants that Supabase gives authenticated.

create table unit_conversion (
  household_id  uuid not null references household(id) on delete cascade,
  from_unit     text not null,
  to_unit       text not null,
  factor        numeric not null,
  updated_at    timestamptz not null default now(),
  sync_seq      bigint not null default nextval('sync_seq_global'),
  primary key (household_id, from_unit, to_unit),
  constraint unit_conversion_units_not_blank check (btrim(from_unit) <> '' and btrim(to_unit) <> ''),
  constraint unit_conversion_units_differ check (from_unit <> to_unit),
  constraint unit_conversion_factor_positive check (factor > 0 and factor <> 'NaN')
);
call setup_scoped('unit_conversion');
call publish_realtime('unit_conversion');
