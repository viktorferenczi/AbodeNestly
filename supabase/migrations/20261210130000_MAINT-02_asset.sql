-- MAINT-02-db: asset, a thing the household owns (kind, brand, model, serial, room, purchase date and price, warranty end,
-- notes, a QR code). Created here, following docs/schema.sql (no earlier migration made it). The file is dated after the
-- migrations already applied.
--
-- Differences from the baseline DDL:
--  * name must not be blank, as the other household-scoped name columns.
--  * maint_task.asset_id gets its foreign key here (MAINT-03-db left it open because asset did not exist).
-- purchase_price is numeric (AC2) and warranty_until a date. qr_code is generated on insert (AC1) and unique.
-- Assets are plain scoped rows: members write them directly through RLS, synced by the outbox. The module flag
-- (module_maintenance) is enforced by the sync layer (X7), not here.

create table asset (
  id              uuid primary key default gen_random_uuid(),
  household_id    uuid not null references household(id) on delete cascade,
  house_id        uuid references house(id),
  name            text not null,
  kind            text,                             -- boiler | hvac | roof | appliance ...
  brand           text,
  model           text,
  serial          text,
  room            text,
  purchase_date   date,
  purchase_price  numeric,
  warranty_until  date,
  qr_code         text unique default encode(gen_random_bytes(8), 'hex'),
  notes           text,
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now(),
  deleted_at      timestamptz,
  sync_seq        bigint not null default nextval('sync_seq_global'),
  constraint asset_name_not_blank check (btrim(name) <> '')
);
call setup_scoped('asset');
call publish_realtime('asset');

alter table maint_task add constraint maint_task_asset_fk foreign key (asset_id) references asset(id);
