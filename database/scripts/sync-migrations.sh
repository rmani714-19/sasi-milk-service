#!/usr/bin/env bash
# Keeps ./migrations in step with the application's own copy while both exist.
#
#   scripts/sync-migrations.sh          copy new / changed files from backend/ into database/migrations
#   scripts/sync-migrations.sh --check  only compare; exit 1 if they differ (use it in CI)
#
# Rule: a migration file that has been applied anywhere is NEVER edited — add a new V<next>__*.sql instead.
# (Flyway stores a checksum of every applied file and refuses to run if one changes.)
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
src="${here}/../backend/src/main/resources/db/migration"
dst="${here}/migrations"
[ -d "$src" ] || { echo "application migrations not found at $src (this folder was moved out of the repo?)" >&2; exit 2; }

if diff -rq "$src" "$dst" -x README.md > /tmp/migration-diff.txt; then
  echo "migrations are in sync ($(ls "$dst"/V*.sql | wc -l | tr -d ' ') files)"
  exit 0
fi
cat /tmp/migration-diff.txt
[ "${1:-}" = "--check" ] && { echo "migrations differ" >&2; exit 1; }

# never overwrite an existing file with a different one — that would change an applied migration
changed="$(diff -rq "$src" "$dst" -x README.md | grep '^Files .* differ' || true)"
[ -z "$changed" ] || { echo "An existing migration file differs. Applied migrations must not be edited; resolve by hand." >&2; exit 1; }
cp -n "$src"/V*.sql "$dst"/
echo "copied new migration files"
