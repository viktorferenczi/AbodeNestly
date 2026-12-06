-- MAINT-16-db: task_consumable, the things to buy before a maintenance job. Created here, following
-- docs/schema.sql (no earlier migration made it). The file is dated after the migrations already applied.
--
-- Difference from the baseline DDL: name must not be blank, as the other household-scoped name columns.
-- quantity is nullable (AC2): "some paint" needs no number. Sending the rows to a shopping list is X3-api's.
-- The module flag (module_maintenance) is enforced by the sync layer (X7), not here.

create table task_consumable (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  task_id       uuid not null references maint_task(id) on delete cascade,
  name          text not null,
  quantity      numeric,
  unit          text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint task_consumable_name_not_blank check (btrim(name) <> '')
);
call setup_scoped('task_consumable');
call publish_realtime('task_consumable');
