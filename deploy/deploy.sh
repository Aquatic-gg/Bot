#!/usr/bin/env bash
# Rolls the production stack (compose.yaml next to this file) to a published image, back, or from a backup.
#   deploy.sh deploy <tag|image>     pull, back the database up, replace the bot, wait for its health check; a failure
#                                    puts the previous image back
#   deploy.sh rollback               the previous image again (the one before the last successful deploy)
#   deploy.sh restore <dump> --yes   replace the database with a dump from the backup volume, then start the bot
#   deploy.sh status                 the running and the previous image, and the containers
# A tag ("sha-1a2b3c4", "latest") means ghcr.io/aquatic-gg/bot:<tag>; anything with a "/" is taken as a full image name.
# Environment: BOT_IMAGE_REPO (the image name without a tag), DEPLOY_WAIT_SECONDS (health wait, default 180),
# DEPLOY_PULL=0 (use the image already on this machine, e.g. after docker load).
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

image_repo=${BOT_IMAGE_REPO:-ghcr.io/aquatic-gg/bot}
wait_seconds=${DEPLOY_WAIT_SECONDS:-180}
state=.state
mkdir -p "$state"

die() { echo "deploy: $*" >&2; exit 1; }
say() { echo "deploy: $*"; }
read_state() { if [ -f "$state/$1" ]; then cat "$state/$1"; fi; }

[ -f .env ] || die ".env is missing next to deploy.sh (see README, Deployment)"

# compose.yaml insists on BOT_IMAGE even for commands that do not start the bot.
export BOT_IMAGE
BOT_IMAGE=$(read_state current)
BOT_IMAGE=${BOT_IMAGE:-bot:none}

# Starts the database and the bot on an image and waits until both are healthy; non-zero when they are not.
bring_up() {
    BOT_IMAGE=$1 docker compose up -d --wait --wait-timeout "$wait_seconds" postgres bot
}

# Dumps the database before anything changes; prints the dump's file name. Nothing to dump on a first install.
backup_now() {
    if [ -z "$(docker compose ps --status running --quiet postgres)" ]; then
        say "no database running yet, nothing to back up"
        return 0
    fi
    local out file
    out=$(docker compose run --rm -T --no-deps backup once) || die "the backup failed; nothing was changed"
    file=$(printf '%s\n' "$out" | sed -n 's|^backup: /backups/||p' | tail -n 1)
    [ -n "$file" ] || die "the backup printed no file name; nothing was changed"
    echo "$file" > "$state/predeploy"
    say "backup taken: $file (in the backup volume)"
}

record() {
    BOT_IMAGE=$1
    local current
    current=$(read_state current)
    if [ -n "$current" ] && [ "$current" != "$1" ]; then echo "$current" > "$state/previous"; fi
    echo "$1" > "$state/current"
}

deploy() {
    local ref=${1:?usage: deploy.sh deploy <tag|image>} pinned previous
    case "$ref" in */*) ;; *) ref="$image_repo:$ref" ;; esac
    if [ "${DEPLOY_PULL:-1}" = 1 ]; then
        docker pull --quiet "$ref" > /dev/null || die "cannot pull $ref; nothing was changed"
    fi
    # The digest, not the tag, is what runs and what a rollback returns to: a moved tag changes neither.
    pinned=$(docker image inspect --format '{{if .RepoDigests}}{{index .RepoDigests 0}}{{end}}' "$ref") || die "no image $ref on this machine"
    pinned=${pinned:-$ref}
    previous=$(read_state current)
    backup_now
    say "starting $pinned"
    if bring_up "$pinned"; then
        record "$pinned"
        say "healthy; running $pinned"
        docker compose up -d backup
        return 0
    fi
    say "$pinned did not become healthy (docker compose logs bot shows why)"
    if [ -z "$previous" ]; then
        die "there is no previous version to return to; the failing containers are left for inspection"
    fi
    say "putting $previous back"
    if bring_up "$previous"; then
        die "rolled back to $previous; the deploy of $pinned failed"
    fi
    die "the previous version does not start either. A release that migrated the database leaves it newer than the previous build accepts: restore the backup taken before this deploy ($(read_state predeploy)) with: ./deploy.sh restore $(read_state predeploy) --yes"
}

rollback() {
    local previous
    previous=$(read_state previous)
    [ -n "$previous" ] || die "no previous version is recorded"
    say "rolling back to $previous"
    bring_up "$previous" || die "$previous is not healthy; if a migration of the newer release is the cause, restore the pre-deploy backup (deploy.sh restore <dump> --yes)"
    read_state current > "$state/previous"
    echo "$previous" > "$state/current"
    say "healthy; running $previous"
}

restore() {
    local file=${1:?usage: deploy.sh restore <dump> --yes}
    [ "${2:-}" = --yes ] || die "restore replaces the whole database with $file; repeat with --yes"
    case "$file" in */* | .*) die "give the dump's file name inside the backup volume (bot-<time>.dump), without a path" ;; esac
    local image
    image=$(read_state current)
    [ -n "$image" ] || die "nothing has been deployed yet, so there is no image to start afterwards"
    say "stopping the bot"
    docker compose stop bot
    docker compose up -d --wait postgres
    docker compose run --rm -T --no-deps --entrypoint /bin/sh backup /scripts/restore.sh "/backups/$file" --recreate
    say "starting the bot"
    bring_up "$image" || die "the bot is not healthy after the restore"
    say "restored from $file; running $image"
}

status() {
    say "running:  $(read_state current)"
    say "previous: $(read_state previous)"
    docker compose ps
}

case "${1:-}" in
    deploy) shift; deploy "$@" ;;
    rollback) rollback ;;
    restore) shift; restore "$@" ;;
    status) status ;;
    *) die "usage: deploy.sh deploy <tag|image> | rollback | restore <dump> --yes | status" ;;
esac
