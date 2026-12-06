-- MAINT-03-db: maint_task, the household's maintenance jobs. A recurring job keeps an RFC 5545 rrule and the
-- date it is next due; a one-off job keeps rrule null (MAINT-04 uses the same table). Created here, following
-- docs/schema.sql (no earlier migration made it). The file is dated after the migrations already applied.
--
-- Differences from the baseline DDL:
--  * asset_id has no FK yet because asset does not exist; MAINT-02-db adds it.
--  * title must not be blank, as the other household-scoped name columns.
-- next_due is a `date` (AC2): no time component. Rolling next_due when a task is done is MAINT-05-api's.
-- The module flag (module_maintenance) is enforced by the sync layer (X7), not here.

create table maint_task (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  house_id      uuid references house(id),
  asset_id      uuid,                               -- FK to asset added by MAINT-02-db
  title         text not null,
  description   text,
  rrule         text,                               -- RFC 5545, null = one-off
  next_due      date,
  assigned_to   uuid references auth.users(id),
  season        text check (season in ('spring','summer','autumn','winter')),
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint maint_task_title_not_blank check (btrim(title) <> '')
);
call setup_scoped('maint_task');
call publish_realtime('maint_task');
create index maint_task_due_idx on maint_task(household_id, next_due) where deleted_at is null;

-- The shopping line a task's consumables create (X3) points back at the task; deleting the task keeps the line.
alter table list_item add constraint list_item_task_fk
  foreign key (maint_task_id) references maint_task(id) on delete set null;
