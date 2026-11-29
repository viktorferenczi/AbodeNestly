-- X5-db: pantry_movement, the only way pantry_item.quantity changes (SPEC §5, §9 X5). Created here, following
-- docs/schema.sql. The file is dated after the migrations already applied, so it sorts last.
--
-- Differences from the baseline DDL:
--  * Same-household FK: (pantry_item_id, household_id) references pantry_item(id, household_id), the unique
--    key PANT-02-db added for this. RLS only checks membership of the movement's own household, so a plain
--    pantry_item_id FK would let a member move another household's stock.
--  * delta <> 0 and not NaN: a zero movement means nothing and would clutter History.
--
-- Append-only for members: insert, update and delete are revoked from anon and authenticated, then insert is
-- granted per column. Editing or deleting a movement would make History disagree with the quantity; a
-- correction is a new `adjusted` movement. The setup_scoped policies for update/delete stay but have no
-- privilege behind them. actor_id is left out of the grant: a BEFORE INSERT trigger sets it from the caller
-- (null for service or cron inserts), so a client naming it fails with 42501. created_at, updated_at,
-- sync_seq and deleted_at take their defaults or the sync trigger and need no grant.
--
-- Triggers on insert: BEFORE triggers run in name order (pantry_movement_actor, pantry_movement_sync); they
-- touch different columns, so the order does not matter. Then the AFTER trigger applies the delta.
--
-- Apply: apply_pantry_movement is security definer (owner = migration role, search_path = public) so it can
-- update quantity past the column grants of PANT-02-db. The update fires pantry_item's sync trigger, so
-- updated_at/sync_seq move and clients pull the new quantity. There is no clamping at 0: plain addition keeps
-- concurrent offline edits additive. Whether a negative result is clamped or rejected is a push-time
-- (PANT-03-api) decision. A movement on a soft-deleted item still applies.

create table pantry_movement (
  id              uuid primary key default gen_random_uuid(),
  household_id    uuid not null references household(id) on delete cascade,
  pantry_item_id  uuid not null,
  delta           numeric not null,
  reason          text not null,
  actor_id        uuid references auth.users(id),
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now(),
  deleted_at      timestamptz,
  sync_seq        bigint not null default nextval('sync_seq_global'),
  constraint pantry_movement_delta_nonzero check (delta <> 0 and delta <> 'NaN'::numeric),
  constraint pantry_movement_reason_check
    check (reason in ('added','used','restocked','discarded','adjusted')),
  foreign key (pantry_item_id, household_id) references pantry_item(id, household_id) on delete cascade
);
call setup_scoped('pantry_movement');
create index pantry_movement_item_idx on pantry_movement(pantry_item_id, created_at);

revoke insert, update, delete on pantry_movement from anon, authenticated;
grant insert (id, household_id, pantry_item_id, delta, reason) on pantry_movement to authenticated;

create or replace function set_pantry_movement_actor() returns trigger
language plpgsql as $$
begin
  new.actor_id := auth.uid();
  return new;
end $$;
create trigger pantry_movement_actor before insert on pantry_movement
  for each row execute function set_pantry_movement_actor();

create or replace function apply_pantry_movement() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  update pantry_item set quantity = quantity + new.delta
    where id = new.pantry_item_id and household_id = new.household_id;
  return new;
end $$;
create trigger pantry_movement_apply after insert on pantry_movement
  for each row execute function apply_pantry_movement();

call publish_realtime('pantry_movement');
