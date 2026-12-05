-- PANT-12-db: recipe and recipe_ingredient, the household's recipes and what each needs. Created here, following
-- docs/schema.sql (no earlier migration made them). The file is dated after the migrations already applied, so it
-- sorts last.
--
-- Additions to the baseline DDL:
--  * name must not be blank on both tables;
--  * an ingredient quantity is null (no amount stated, "salt") or greater than zero and a real number (numeric
--    accepts 'NaN', which compares greater than zero);
--  * (id, household_id) is unique on recipe, so recipe_ingredient can use a same-household composite FK. RLS only
--    checks the caller's membership of the row's household, so a plain recipe_id FK would let a member attach an
--    ingredient to another household's recipe. The ingredient keeps `on delete cascade` for a hard delete (a
--    household purge); members soft-delete, and a soft-deleted recipe keeps its ingredient rows;
--  * list-screen indexes: recipes by name and a recipe's live ingredients.
-- Members write name, instructions, recipe_id, quantity, unit and deleted_at; the server owns the rest
-- (name_key is generated). Like category, the tables keep the table-level insert/update grants that Supabase gives
-- authenticated by default.

create table recipe (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  name          text not null,
  instructions  text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint recipe_name_not_blank check (btrim(name) <> ''),
  constraint recipe_id_household_uk unique (id, household_id)  -- target of recipe_ingredient's same-household FK
);
call setup_scoped('recipe');
call publish_realtime('recipe');
create index recipe_name_idx on recipe (household_id, name) where deleted_at is null;

create table recipe_ingredient (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  recipe_id     uuid not null,
  name          text not null,
  name_key      text generated always as (name_key(name)) stored,
  quantity      numeric,
  unit          text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  sync_seq      bigint not null default nextval('sync_seq_global'),
  constraint recipe_ingredient_name_not_blank check (btrim(name) <> ''),
  constraint recipe_ingredient_quantity_positive check (quantity is null or (quantity > 0 and quantity <> 'NaN')),
  constraint recipe_ingredient_recipe_fk foreign key (recipe_id, household_id)
    references recipe(id, household_id) on delete cascade
);
call setup_scoped('recipe_ingredient');
call publish_realtime('recipe_ingredient');
create index recipe_ingredient_recipe_idx on recipe_ingredient (recipe_id) where deleted_at is null;

-- Soft-deleted ingredients are purged like their recipe (children before parents). Same list as before, plus
-- recipe_ingredient.
create or replace function purge_soft_deleted() returns void
language plpgsql security definer set search_path = public as $$
declare t text;
begin
  foreach t in array array['list_item','shopping_list','pantry_item','maint_log','maint_task','asset',
                           'item_price','store','location','category','recipe_ingredient','recipe','contractor','house','attachment']
  loop
    continue when to_regclass(t) is null;  -- tables added by later stories are purged once they exist
    execute format('delete from %I where deleted_at < now() - interval ''30 days''', t);
  end loop;
end $$;
revoke execute on function purge_soft_deleted() from public, anon, authenticated, service_role;
