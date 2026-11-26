-- Health report for the SASI database: schema, indexes, privileges, migration state.
-- psql -d sasi_milk_service -v app=sasi_app -v bak=sasi_backup -f verify.sql
\pset border 1
\echo '== server'
select version();
\echo '== extensions (need pgcrypto and btree_gist)'
select extname, extversion from pg_extension where extname in ('pgcrypto','btree_gist') order by 1;
\echo '== schema objects'
select
  (select count(*) from information_schema.tables where table_schema='public' and table_type='BASE TABLE') as tables,
  (select count(*) from pg_indexes where schemaname='public') as indexes,
  (select count(*) from pg_constraint c join pg_namespace n on n.oid=c.connamespace where n.nspname='public' and c.contype='f') as foreign_keys,
  (select count(*) from pg_constraint c join pg_namespace n on n.oid=c.connamespace where n.nspname='public' and c.contype='x') as exclusion_constraints,
  (select count(*) from pg_sequences where schemaname='public') as sequences;
\echo '== migrations applied (Flyway)'
select to_regclass('public.flyway_schema_history') is not null as has_history \gset
\if :has_history
  select count(*) as applied, max(version::int) as latest_version, bool_and(success) as all_successful
    from flyway_schema_history where version is not null;
\else
  \echo '   (no flyway_schema_history table — the schema was not applied by Flyway)'
\endif
\echo '== reference data'
select (select count(*) from roles) as roles, (select count(*) from users) as users, (select count(*) from shifts) as shifts;
\echo '== tables the application role cannot reach (should be none)'
select c.relname as table_name
  from pg_class c
 where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p')
   and not coalesce(case when c.relkind in ('r','p') then has_table_privilege(:'app', c.oid, 'select,insert,update,delete') end, true)
   and c.relname <> 'flyway_schema_history'
 order by 1;
\echo '== sequences the application role cannot use (should be none)'
select c.relname as sequence_name
  from pg_class c
 where c.relnamespace = 'public'::regnamespace and c.relkind = 'S'
   and not coalesce(case when c.relkind = 'S' then has_sequence_privilege(:'app', c.oid, 'usage,select,update') end, true)
 order by 1;
\echo '== size'
select pg_size_pretty(pg_database_size(current_database())) as database_size;
