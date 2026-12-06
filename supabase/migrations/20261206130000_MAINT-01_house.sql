-- MAINT-01-db: house, the household's house profile (name, address, build year, notes). Created here, following
-- docs/schema.sql (no earlier migration made it). The file is dated after the migrations already applied.
--
-- Differences from the baseline DDL:
--  * name must not be blank, as the other household-scoped name columns (location, pantry_item).
--  * build_year is nullable (AC2) and, when set, a four-digit year: 1000..9999.
-- house is a plain scoped table: members write it directly through RLS, synced by the outbox. The module flag
-- (module_maintenance) is enforced by the sync layer (X7), not here.

create table house (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  name          text not null,
  address       text,
  build_year    int,
  notes         text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint house_name_not_blank check (btrim(name) <> ''),
  constraint house_build_year_range check (build_year is null or build_year between 1000 and 9999)
);
call setup_scoped('house');
call publish_realtime('house');
