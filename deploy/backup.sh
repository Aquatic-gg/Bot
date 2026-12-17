#!/bin/sh
# Database dumps for the production stack, run inside the backup container (PG* variables point at the database).
#   loop   a dump now and then every BACKUP_INTERVAL_HOURS; each good dump prunes the old ones
#   once   one dump, the last line names the file ("backup: /backups/bot-<UTC time>.dump")
#   fresh  exit 0 when a dump younger than twice the interval exists (the container health check)
# Keeps at least the 3 newest dumps however old they are, so a failing schedule never deletes the last good ones.
set -eu

dir=/backups
interval_hours=${BACKUP_INTERVAL_HOURS:-24}
keep_days=${BACKUP_KEEP_DAYS:-14}
min_keep=3

take() {
    stamp=$(date -u +%Y%m%dT%H%M%SZ)
    tmp="$dir/.bot-$stamp.tmp"
    final="$dir/bot-$stamp.dump"
    # Custom format: compressed, and pg_restore can pick parts of it. No owners or grants: the restore runs as the
    # schema owner and the bot grants its app role again at every start.
    if ! pg_dump --format=custom --no-owner --no-acl --file="$tmp"; then
        rm -f "$tmp"
        echo "backup: pg_dump failed" >&2
        return 1
    fi
    # A dump that pg_restore cannot list is not a backup.
    if ! pg_restore --list "$tmp" > /dev/null; then
        rm -f "$tmp"
        echo "backup: the dump is unreadable" >&2
        return 1
    fi
    if ! mv "$tmp" "$final"; then
        rm -f "$tmp"
        echo "backup: cannot move the dump into place" >&2
        return 1
    fi
    echo "backup: $final"
}

prune() {
    # The UTC stamp in the name sorts by age: newest first, everything past the newest $min_keep that is older than
    # $keep_days goes.
    find "$dir" -maxdepth 1 -name 'bot-*.dump' | sort -r | tail -n +$((min_keep + 1)) | while read -r old; do
        if [ -n "$(find "$old" -mtime +"$keep_days")" ]; then
            rm -f "$old"
        fi
    done
}

case "${1:-}" in
    once)
        take
        prune
        ;;
    fresh)
        [ -n "$(find "$dir" -maxdepth 1 -name 'bot-*.dump' -mmin -$((interval_hours * 120)))" ]
        ;;
    loop)
        trap 'exit 0' TERM INT
        while true; do
            if take; then prune; fi
            sleep $((interval_hours * 3600)) &
            wait $!
        done
        ;;
    *)
        echo "usage: backup.sh loop|once|fresh" >&2
        exit 2
        ;;
esac
