# Migrations

Plain SQL files applied by Flyway, in version order (`V1`, `V2`, … `V31`). Flyway records each one in the
`flyway_schema_history` table together with a checksum.

* **Add** a change as a new file `V<next>__short_description.sql`. Never edit or rename a file that has already been
  applied anywhere — Flyway will refuse to run (checksum mismatch).
* Write migrations so they can run as the non-superuser owner role. Extensions are created by the bootstrap script.
* Some old tables are intentionally still here even though the application no longer uses them (for example the
  bank-account tables, V2 / V18 / V19 / V23) — migrations are history, and dropping data is a separate, deliberate step.
* `../scripts/sync-migrations.sh` copies new files from the application repo while it still carries its own copy.
