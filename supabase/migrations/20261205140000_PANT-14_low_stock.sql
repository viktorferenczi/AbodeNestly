-- PANT-14-db: X1, a pantry item that falls to its low line is put on the shopping list once. Created here,
-- following docs/schema.sql. The file is dated after the migrations already applied, so it sorts last.
--
-- Differences from the baseline function in docs/schema.sql:
--  * It does not read OLD on INSERT (plpgsql raises "record old is not assigned yet"): TG_OP decides
--    whether there is an earlier state. A new item that is already low counts as crossing, there was no
--    state above the line before it.
--  * "Already low" is a null-safe test: an item whose old threshold was null had no low line, so setting
--    one that the quantity is at or below crosses it. Raising the threshold over the quantity crosses too.
--  * The oldest list is `order by created_at, id`, so two lists created in the same instant do not make the
--    choice depend on the plan.
--  * security definer (search_path = public): the trigger also fires from apply_pantry_movement, and the
--    insert must not depend on the caller's grants or on RLS. It only ever writes the item's own household.
-- The partial unique index list_item_open_pantry_idx (SHOP-03) keeps one open pantry line per item per list;
-- `on conflict do nothing` makes a repeat crossing a no-op against it. created_by stays null: the
-- low-stock notice that names the actor is X1-db's.

create or replace function pantry_low_stock_to_list() returns trigger
language plpgsql security definer set search_path = public as $$
declare
  target_list uuid;
  was_low boolean := false;
begin
  if new.deleted_at is not null or not new.auto_add or new.low_threshold is null then return new; end if;
  if new.quantity > new.low_threshold then return new; end if;
  if tg_op = 'UPDATE' then
    was_low := old.low_threshold is not null and old.quantity <= old.low_threshold;
  end if;
  if was_low then return new; end if;                -- already low: no second line
  if not (select module_shopping from household where id = new.household_id) then return new; end if;

  select id into target_list from shopping_list
    where household_id = new.household_id and deleted_at is null and archived_at is null
      and not is_template
    order by created_at, id limit 1;
  if target_list is null then return new; end if;    -- no eligible list: nothing happens

  insert into list_item(household_id, list_id, name, quantity, unit, source, pantry_item_id)
    values (new.household_id, target_list, new.name, greatest(new.low_threshold * 2 - new.quantity, 1),
            new.unit, 'pantry', new.id)
  on conflict do nothing;
  return new;
end $$;
revoke execute on function pantry_low_stock_to_list() from public, anon, authenticated;

create trigger pantry_item_low_stock after insert or update of quantity, low_threshold on pantry_item
  for each row execute function pantry_low_stock_to_list();
