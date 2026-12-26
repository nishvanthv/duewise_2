#!/usr/bin/env bash
# Applies every migration to an EMPTY database in version order, then checks tenant isolation.
# Connection comes from the usual PG* variables; use an ordinary role, not a superuser.
set -euo pipefail
cd "$(dirname "$0")/.."
db=src/main/resources/db

files=$(find "$db/migration" "$db/migration_postgres" -name 'V*__*.sql' -printf '%f\t%p\n' | sort -V)
duplicates=$(cut -f1 <<<"$files" | sed 's/__.*//' | uniq -d)
if [[ -n $duplicates ]]; then
    echo "Duplicate migration versions: $duplicates" >&2
    exit 1
fi
while IFS=$'\t' read -r name path; do
    echo "Applying $name"
    psql -X -q -v ON_ERROR_STOP=1 --single-transaction -f "$path"
done <<<"$files"
psql -X -q -v ON_ERROR_STOP=1 -o /dev/null -f scripts/rls_check.sql
