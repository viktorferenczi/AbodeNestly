-- PANT-16-sync: lets the clients pull the notification inbox (DESIGN B10, SPEC §10).
-- The table PANT-16-db created had no updated_at or sync_seq, so `GET /sync` could not carry it. It gets the
-- standard sync fields and trigger; pulls run as the caller, so the existing notification_self policy
-- already limits every pull to the caller's own rows. Clients mark a notice read with a `read_at` upsert
-- (api/_lib/sync/tables.ts allows only that column).

alter table notification
  add column updated_at timestamptz not null default now(),
  add column sync_seq   bigint not null default nextval('sync_seq_global');

create trigger notification_sync before insert or update on notification
  for each row execute function set_sync_fields();
create index notification_sync_idx on notification (household_id, sync_seq);

do $$
begin
  if not exists (select 1 from pg_publication_tables
                 where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'notification') then
    alter publication supabase_realtime add table public.notification;
  end if;
end $$;
