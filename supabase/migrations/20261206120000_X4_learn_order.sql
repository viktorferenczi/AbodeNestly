-- X4-db: each check-off at a store teaches the order the household walked it (SPEC §9 X4, SHOP-06). Created here,
-- following docs/schema.sql; the table is SHOP-06-db's. The file is dated after the migrations already applied.
--
-- Differences from the baseline function in docs/schema.sql:
--  * The trigger has a WHEN clause (checked false -> true), so AC3 holds by construction: an update to any
--    other column of an already-checked row never reaches the function.
--  * A soft-deleted row teaches nothing, and the rank counts only live checked rows of the same list.
--  * security definer (search_path = public): store_item_order is written by the trigger, never by the
--    caller's grants, and it only ever writes the item's own household.
-- No store on the list means no write (AC2). Shopping off needs no check here: X7 rejects the check-off
-- mutation before it reaches this row.

create or replace function learn_store_order() returns trigger
language plpgsql security definer set search_path = public as $$
declare sid uuid; pos int;
begin
  if new.deleted_at is not null then return new; end if;
  select store_id into sid from shopping_list where id = new.list_id;
  if sid is null then return new; end if;
  select count(*) into pos from list_item
    where list_id = new.list_id and checked and deleted_at is null and id <> new.id;
  insert into store_item_order(household_id, store_id, name_key, mean_position)
    values (new.household_id, sid, new.name_key, pos)
  on conflict (store_id, name_key) do update
    set mean_position = (store_item_order.mean_position * store_item_order.samples + pos)
                        / (store_item_order.samples + 1),
        samples = store_item_order.samples + 1,
        updated_at = now();
  return new;
end $$;
revoke execute on function learn_store_order() from public, anon, authenticated;

create trigger list_item_learn after update on list_item
  for each row when (new.checked and not old.checked)
  execute function learn_store_order();
