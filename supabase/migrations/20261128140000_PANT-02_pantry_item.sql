-- PANT-02-db: pantry_item, the household's stock. Created here, following docs/schema.sql (no earlier
-- migration made it). The file is dated after the migrations already applied, so it sorts last.
--
-- Differences from the baseline DDL:
--  * location: composite FK on (location_id, household_id), as store_item_order does (SHOP-06). RLS only
--    checks the caller's membership of the row's household, so a plain location_id FK would let a member
--    point an item at another household's location. `on delete set null (location_id)` (Postgres 15+)
--    clears only location_id; household_id is not null and must stay.
--  * category_id has no FK yet because category does not exist; PANT-08-db adds it.
--  * name must not be blank, and (id, household_id) is unique so later tables (pantry_movement, X5) can
--    use same-household composite FKs.
--
-- Quantity (SPEC §5, §8): members never write pantry_item.quantity. Supabase's default privileges give
-- authenticated table-level insert/update, so those are revoked and re-granted per column, leaving out
-- quantity. A direct `update ... set quantity` or an insert naming quantity fails with 42501 and a new item
-- starts at the default of 1. Columns a trigger assigns (updated_at, sync_seq) need no grant. The movement
-- trigger of X5-db will change quantity from a security definer function that runs as its owner, which
-- these revokes do not touch. A new pantry_item column must be added to the grants below to be writable.

create table pantry_item (
  id              uuid primary key default gen_random_uuid(),
  household_id    uuid not null references household(id) on delete cascade,
  location_id     uuid,
  category_id     uuid,                              -- FK to category added by PANT-08-db
  name            text not null,
  name_key        text generated always as (name_key(name)) stored,
  quantity        numeric not null default 1,
  unit            text,
  low_threshold   numeric,                           -- null = never auto-add
  auto_add        boolean not null default true,
  barcode         text references product(barcode),
  added_at        date not null default current_date,
  expires_at      date,
  note            text,
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now(),
  deleted_at      timestamptz,
  sync_seq        bigint not null default nextval('sync_seq_global'),
  constraint pantry_item_name_not_blank check (btrim(name) <> ''),
  constraint pantry_item_id_household_uk unique (id, household_id),
  foreign key (location_id, household_id) references location(id, household_id) on delete set null (location_id)
);
call setup_scoped('pantry_item');
create index pantry_item_expires_idx on pantry_item(household_id, expires_at) where deleted_at is null;

revoke insert, update on pantry_item from anon, authenticated;
grant insert (id, household_id, location_id, category_id, name, unit, low_threshold, auto_add, barcode,
              added_at, expires_at, note, deleted_at)
  on pantry_item to authenticated;
-- No id: a client cannot change a row's key. household_id is here only because the /sync upsert lists it in
-- its `do update set`; its guard makes that a no-op.
grant update (household_id, location_id, category_id, name, unit, low_threshold, auto_add, barcode,
              added_at, expires_at, note, deleted_at)
  on pantry_item to authenticated;

call publish_realtime('pantry_item');

-- list_item.pantry_item_id was left without its FK until this table existed (SHOP-03). The column could
-- not point at a real row before now, so any value is dangling and is cleared to let the FK be added.
update list_item set pantry_item_id = null where pantry_item_id is not null;
alter table list_item add constraint list_item_pantry_fk
  foreign key (pantry_item_id) references pantry_item(id) on delete set null;
