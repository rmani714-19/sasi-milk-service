-- Re-apply the application's privileges on tables and sequences that ALREADY exist.
-- Needed after restoring a dump, or when pointing this setup at a database that was not created by it.
-- Run as the owner or the superuser:   psql -d sasi_milk_service -v app=sasi_app -v bak=sasi_backup -f grant-app-privileges.sql
grant usage on schema public to :"app", :"bak";
grant select, insert, update, delete on all tables in schema public to :"app";
grant usage, select, update on all sequences in schema public to :"app";
-- Flyway's own history table is the owner's business; the app has no need to write to it.
select format('revoke insert, update, delete on public.flyway_schema_history from %I', :'app')
 where to_regclass('public.flyway_schema_history') is not null \gexec
