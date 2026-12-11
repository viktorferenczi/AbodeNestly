-- MAINT-05-db: maint_log, the record of a finished job (date, person, contractor, cost, notes). Created here, following
-- docs/schema.sql (no earlier migration made it); the file is dated after the migrations already applied.
--
-- No difference from the baseline DDL. cost is numeric (AC1) and done_at a date (AC2): a date column stores the day only,
-- and a value that is not a date is rejected by the type. task_id, asset_id and contractor_id are optional, so a log can
-- record a one-off job. The roll of maint_task.next_due on completion is MAINT-05-api; later edits are MAINT-06.
-- Log rows are plain scoped rows: members write them directly through RLS, synced by the outbox. The module flag
-- (module_maintenance) is enforced by the sync layer (X7), not here.

create table maint_log (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  task_id       uuid references maint_task(id),
  asset_id      uuid references asset(id),
  done_at       date not null default current_date,
  done_by       uuid references auth.users(id),
  contractor_id uuid references contractor(id),
  cost          numeric,
  notes         text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global')
);
call setup_scoped('maint_log');
create index maint_log_asset_idx on maint_log(asset_id, done_at);
call publish_realtime('maint_log');
