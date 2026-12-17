#!/bin/sh
# Restores a dump from backup.sh into an empty database, run inside the backup container.
#   restore.sh <dump> [database] [--recreate]
# database defaults to PGDATABASE and is created when missing. A database that already holds tables is refused;
# --recreate drops and creates it first (the production recovery, see deploy.sh restore).
set -eu

dump=${1:?usage: restore.sh <dump> [database] [--recreate]}
shift
target=${PGDATABASE:?}
recreate=no
for arg in "$@"; do
    case "$arg" in
        --recreate) recreate=yes ;;
        *) target=$arg ;;
    esac
done

[ -r "$dump" ] || { echo "restore: cannot read $dump" >&2; exit 1; }
pg_restore --list "$dump" > /dev/null || { echo "restore: $dump is not a readable dump" >&2; exit 1; }

case "$target" in
    *[!a-zA-Z0-9_]* | '') echo "restore: the database name is letters, digits and underscores only" >&2; exit 1 ;;
esac

# Maintenance connection: the database being replaced cannot be the one connected to.
admin() { psql --no-psqlrc --quiet --tuples-only --no-align --set ON_ERROR_STOP=1 --dbname=postgres "$@"; }

if [ "$recreate" = yes ]; then
    admin --command="DROP DATABASE IF EXISTS \"$target\" WITH (FORCE)"
fi
exists=$(admin --command="SELECT 1 FROM pg_database WHERE datname = '$target'")
if [ -z "$exists" ]; then
    admin --command="CREATE DATABASE \"$target\" OWNER \"$PGUSER\""
fi

tables=$(psql --no-psqlrc --quiet --tuples-only --no-align --set ON_ERROR_STOP=1 --dbname="$target" --command="
    SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname NOT IN ('pg_catalog', 'information_schema', 'pg_toast') AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f')")
if [ "$tables" != 0 ]; then
    echo "restore: $target is not empty ($tables relations); nothing was changed" >&2
    exit 1
fi

pg_restore --exit-on-error --no-owner --no-acl --dbname="$target" "$dump"
echo "restore: $dump restored into $target"
