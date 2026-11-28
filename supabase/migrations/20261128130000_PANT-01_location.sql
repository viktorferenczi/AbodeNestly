-- PANT-01-db: hardening for location, which CORE-02 already created with the kind check, RLS, sync
-- trigger and realtime publication.
--
-- Same-household guard for PANT-02-db: RLS only checks that the caller is a member of the row's
-- household, so a plain location_id FK would let a member point a pantry item at another household's
-- location. location gets a unique (id, household_id) so the item can use a composite FK, as SHOP-06
-- did for store.
alter table location add constraint location_id_household_uk unique (id, household_id);

-- The location pickers show the name; an empty one would render as a blank row.
alter table location add constraint location_name_not_blank check (btrim(name) <> '');
