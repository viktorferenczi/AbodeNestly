-- MAINT-09-db: contractor, the household's trades people (name, trade, phone, email, notes). Created here, following
-- docs/schema.sql (no earlier migration made it). The file is dated after the migrations already applied.
--
-- Difference from the baseline DDL: name must not be blank, as the other household-scoped name columns.
-- trade, phone, email and notes are optional (AC2). maint_log.contractor_id points here (MAINT-05-db).
-- Contractors are plain scoped rows: members write them directly through RLS, synced by the outbox. The module flag
-- (module_maintenance) is enforced by the sync layer (X7), not here.

create table contractor (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  name          text not null,
  trade         text,
  phone         text,
  email         text,
  notes         text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint contractor_name_not_blank check (btrim(name) <> '')
);
call setup_scoped('contractor');
call publish_realtime('contractor');
