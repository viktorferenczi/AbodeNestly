-- PANT-16-db: the daily eat-soon notice. Creates the notification and device_token tables from docs/schema.sql
-- (the baseline did not carry them) and enqueue_daily_notifications() with its eat-soon insert, scheduled for
-- 07:00 UTC. The task-due and warranty inserts are MAINT-08-db and MAINT-11-db, which `create or replace`
-- this function; they must keep the eat-soon insert below.
--
-- Differences from the function in docs/schema.sql:
--  * A household that was deleted gets nothing (`h.deleted_at is null`).
--  * revoke execute: it is security definer, so only cron (postgres) runs it, never PostgREST RPC.
-- Rules (SPEC §10): an item that expires from today to 3 days ahead, a live item, the pantry module on, a
-- member who has not left, notification_pref respected (a missing row means on). Deduplicated per item and
-- member over the same 3 day window, so a second run the same day inserts nothing.

create table device_token (
  id          uuid primary key default gen_random_uuid(),
  user_id     uuid not null references auth.users(id) on delete cascade,
  platform    text not null check (platform in ('ios','android','web')),
  token       text not null unique,
  created_at  timestamptz not null default now(),
  last_seen   timestamptz not null default now()
);
alter table device_token enable row level security;
create policy device_token_self on device_token for all using (user_id = auth.uid());

create table notification (
  id            uuid primary key default gen_random_uuid(),
  household_id  uuid not null references household(id) on delete cascade,
  user_id       uuid not null references auth.users(id) on delete cascade,
  type          text not null,
  title         text not null,
  body          text not null,
  data          jsonb not null default '{}',
  created_at    timestamptz not null default now(),
  sent_at       timestamptz,
  read_at       timestamptz
);
alter table notification enable row level security;
create policy notification_self on notification for all using (user_id = auth.uid());
create index notification_unsent_idx on notification(sent_at) where sent_at is null;

create or replace function enqueue_daily_notifications() returns void
language plpgsql security definer set search_path = public as $$
begin
  -- eat soon (3 days)
  insert into notification(household_id, user_id, type, title, body, data)
  select p.household_id, m.user_id, 'eat_soon',
         'Eat soon', p.name || ' expires ' || to_char(p.expires_at, 'DD Mon'),
         jsonb_build_object('pantry_item_id', p.id)
  from pantry_item p
  join household h on h.id = p.household_id and h.module_pantry and h.deleted_at is null
  join member m on m.household_id = p.household_id and m.left_at is null
  left join notification_pref np on np.user_id = m.user_id and np.household_id = p.household_id and np.type = 'eat_soon'
  where p.deleted_at is null and p.expires_at between current_date and current_date + 3
    and coalesce(np.enabled, true)
    and not exists (select 1 from notification n where n.type='eat_soon' and n.user_id=m.user_id
                    and n.data->>'pantry_item_id' = p.id::text and n.created_at > now() - interval '3 days');
end $$;
revoke execute on function enqueue_daily_notifications() from public, anon, authenticated, service_role;

select cron.schedule('daily-notifications', '0 7 * * *', $$select enqueue_daily_notifications()$$);
