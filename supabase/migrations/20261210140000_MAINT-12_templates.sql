-- MAINT-12-db: checklist_template and checklist_template_item, seasonal lists. Created here, following docs/schema.sql
-- (no earlier migration made them). The file is dated after the migrations already applied.
--
-- A row with household_id null is global: every member can read it, nobody can write it (AC1, AC2). A row with a
-- household_id is that household's: members read and write it (AC3). Unlike setup_scoped, the policies therefore allow
-- a null household_id on select, and writes only where household_id is set and the caller is a member. The with check
-- clause keeps a member from moving a row into another household or turning it into a global one.
-- Differences from the baseline DDL: name and title must not be blank, as the other household-scoped name columns.
-- Applying a template is MAINT-12-api's. The module flag (module_maintenance) is enforced by the sync layer (X7).

create table checklist_template (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid references household(id) on delete cascade,
  name          text not null,
  season        text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint checklist_template_name_not_blank check (btrim(name) <> '')
);
create table checklist_template_item (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid references household(id) on delete cascade,
  template_id   uuid not null references checklist_template(id) on delete cascade,
  title         text not null,
  rrule         text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint checklist_template_item_title_not_blank check (btrim(title) <> '')
);

create trigger checklist_template_sync before insert or update on checklist_template
  for each row execute function set_sync_fields();
create trigger checklist_template_item_sync before insert or update on checklist_template_item
  for each row execute function set_sync_fields();
create index checklist_template_sync_idx on checklist_template (household_id, sync_seq);
create index checklist_template_item_sync_idx on checklist_template_item (household_id, sync_seq);
create index checklist_template_item_template_idx on checklist_template_item (template_id);

alter table checklist_template enable row level security;
alter table checklist_template_item enable row level security;
create policy tpl_select on checklist_template for select using (household_id is null or is_member(household_id));
create policy tpl_insert on checklist_template for insert with check (household_id is not null and is_member(household_id));
create policy tpl_update on checklist_template for update using (household_id is not null and is_member(household_id))
  with check (household_id is not null and is_member(household_id));
create policy tpl_delete on checklist_template for delete using (household_id is not null and is_member(household_id));
create policy tpli_select on checklist_template_item for select using (household_id is null or is_member(household_id));
create policy tpli_insert on checklist_template_item for insert with check (household_id is not null and is_member(household_id));
create policy tpli_update on checklist_template_item for update using (household_id is not null and is_member(household_id))
  with check (household_id is not null and is_member(household_id));
create policy tpli_delete on checklist_template_item for delete using (household_id is not null and is_member(household_id));

call publish_realtime('checklist_template');
call publish_realtime('checklist_template_item');
