-- PANT-08-db: category, the household's food categories with a usual shelf life. Created here, following
-- docs/schema.sql (no earlier migration made it). The file is dated after the migrations already applied,
-- so it sorts last.
--
-- Additions to the baseline DDL:
--  * name must not be blank, as location's and pantry_item's;
--  * default_shelf_days is null (no expiry suggestion, the client does the arithmetic) or 1..3650: zero or
--    a negative shelf life suggests nothing sensible;
--  * (id, household_id) is unique, so pantry_item can use a same-household composite FK. RLS only checks
--    the caller's membership of the row's household, so a plain category_id FK would let a member point an
--    item at another household's category.
-- Members write name, default_shelf_days and deleted_at; the server owns the rest. Like location, the
-- table keeps the table-level insert/update grants that Supabase gives authenticated by default.

create table category (
  id                 uuid primary key default gen_random_uuid(),
  household_id       uuid not null references household(id) on delete cascade,
  name               text not null,
  default_shelf_days int,                            -- expiry suggestion
  created_at         timestamptz not null default now(),
  updated_at         timestamptz not null default now(),
  deleted_at         timestamptz,
  sync_seq           bigint not null default nextval('sync_seq_global'),
  constraint category_name_not_blank check (btrim(name) <> ''),
  constraint category_shelf_days_range check (default_shelf_days is null or default_shelf_days between 1 and 3650),
  constraint category_id_household_uk unique (id, household_id)  -- target of pantry_item's same-household FK
);
call setup_scoped('category');
call publish_realtime('category');

-- pantry_item.category_id had no FK until this table existed (PANT-02). No category could exist before now,
-- so any value is dangling and is cleared to let the FK be added. A soft-deleted category keeps the FK; the
-- clients show no category for it. `on delete set null (category_id)` clears only category_id;
-- household_id is not null and must stay.
update pantry_item set category_id = null where category_id is not null;
alter table pantry_item add foreign key (category_id, household_id)
  references category(id, household_id) on delete set null (category_id);

-- Default categories (SPEC §12): copied into each household, next to the default locations, so
-- seed.sql stays global-only and a household can rename or delete them.
create or replace function create_household(p_name text) returns uuid
language plpgsql security definer set search_path = public as $$
declare hid uuid;
begin
  if auth.uid() is null then
    raise exception 'not_authenticated' using errcode = '42501';
  end if;
  insert into household(name, created_by) values (p_name, auth.uid()) returning id into hid;
  insert into member(household_id, user_id, role) values (hid, auth.uid(), 'owner');
  insert into shopping_list(household_id, name) values (hid, 'Groceries');
  insert into location(household_id, name, kind) values
    (hid, 'Fridge', 'fridge'), (hid, 'Freezer', 'freezer'), (hid, 'Pantry', 'pantry');
  insert into category(household_id, name, default_shelf_days) values
    (hid, 'Dairy', 7), (hid, 'Meat', 3), (hid, 'Fish', 2), (hid, 'Fruit & veg', 5), (hid, 'Bakery', 4),
    (hid, 'Frozen', 90), (hid, 'Dry goods', null), (hid, 'Tins & jars', null), (hid, 'Drinks', null),
    (hid, 'Other', null);
  return hid;
end $$;

-- Backfill: households created before this migration get the same defaults. Idempotent, a household that
-- has any category row (even a soft-deleted one) is left alone.
insert into category(household_id, name, default_shelf_days)
select h.id, d.name, d.days
from household h
cross join (values
  ('Dairy', 7), ('Meat', 3), ('Fish', 2), ('Fruit & veg', 5), ('Bakery', 4),
  ('Frozen', 90), ('Dry goods', null), ('Tins & jars', null), ('Drinks', null), ('Other', null)
) as d(name, days)
where not exists (select 1 from category c where c.household_id = h.id);
