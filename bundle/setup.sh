#!/usr/bin/env bash
# Private Nav server setup. Builds everything the server needs into ./data:
#   ./setup.sh                 first build (re-running skips finished stages)
#   ./setup.sh --refresh       rebuild into data/next, then swap it in
#   ./setup.sh --config FILE   use another config file (default private-nav.toml)
set -euo pipefail

usage() { sed -n '2,5s/^# \{0,1\}//p' "$0"; }

cd "$(dirname "$0")"

refresh=0
config=private-nav.toml
while [ $# -gt 0 ]; do
    case "$1" in
        --refresh) refresh=1 ;;
        --config) [ $# -ge 2 ] || { usage >&2; exit 2; }; config=$2; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "setup.sh: unknown argument: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

die() { echo "setup.sh: $*" >&2; exit 1; }

[ -f "$config" ] || die "$config not found. Copy private-nav.example.toml to private-nav.toml, edit it, then run ./setup.sh again."
command -v docker >/dev/null 2>&1 || die "docker is not installed (see README.md)."

CONFIG_FILE=$(cd "$(dirname "$config")" && pwd)/$(basename "$config")
export CONFIG_FILE

if [ "$refresh" = 1 ]; then
    # An interrupted refresh resumes in data/next.
    SETUP_DATA=./data/next
else
    SETUP_DATA=./data
fi
export SETUP_DATA
mkdir -p "$SETUP_DATA"

# The compose file needs a site address for Caddy; setup never starts Caddy.
export SITE_ADDRESS="${SITE_ADDRESS:-setup-not-finished}"

# Password for the temporary Nominatim database (deleted after the search
# stage). Kept in .env so a resumed setup uses the same one.
NOMINATIM_PASSWORD=""
if [ -f .env ]; then
    NOMINATIM_PASSWORD=$(sed -n 's/^NOMINATIM_PASSWORD=//p' .env | tail -n 1)
fi
if [ -z "$NOMINATIM_PASSWORD" ]; then
    NOMINATIM_PASSWORD=$(od -An -tx1 -N16 /dev/urandom | tr -d ' \n')
fi
export NOMINATIM_PASSWORD

compose() { docker compose --profile setup "$@"; }
builder() { compose run --rm builder "$1" --config /config.toml --data /data; }

bundle_value() { sed -n "s/^$1=//p" "$SETUP_DATA/bundle.env" | tail -n 1; }

run_stage() {
    local stage=$1 marker="$SETUP_DATA/.done-$1" start=$SECONDS
    if [ -e "$marker" ]; then
        echo "==> $stage (done before, skipped)"
        return
    fi
    echo "==> $stage"
    "stage_$stage"
    touch "$marker"
    echo "    $stage took $((SECONDS - start)) s"
}

stage_prepare() { builder prepare; }
stage_download() { builder download; }
stage_routing() { builder routing; }
stage_www() { builder www; }
stage_finalize() { builder finalize; }

stage_tiles() {
    STATE=$(bundle_value STATE)
    export STATE
    compose run --rm tiles
}

nominatim_volume() { echo "private-nav_nominatim_db"; }

stage_search() {
    local waited=0 limit=$((6 * 3600)) poll=${SETUP_POLL_SECONDS:-60}
    # Start from an empty database every time.
    compose rm -sfv nominatim >/dev/null
    docker volume rm -f "$(nominatim_volume)" >/dev/null
    compose up -d nominatim
    printf '    waiting for the Nominatim import (this takes a while)'
    until compose exec -T nominatim sudo -u nominatim \
            nominatim admin --check-database --project-dir /nominatim >/dev/null 2>&1; do
        if [ -z "$(compose ps -q --status running nominatim)" ]; then
            echo
            die "Nominatim stopped during its import. Run: docker compose --profile setup logs nominatim (logging is off by default; see README.md)"
        fi
        if [ "$waited" -ge "$limit" ]; then
            echo
            die "Nominatim import did not finish within 6 hours."
        fi
        printf '.'
        sleep "$poll"
        waited=$((waited + poll))
    done
    echo
    compose run --rm photon-import
    compose rm -sfv nominatim >/dev/null
    docker volume rm -f "$(nominatim_volume)" >/dev/null
}

write_env() {
    # .env for `docker compose up -d`: Caddy settings plus the setup password.
    local tmp=.env.tmp
    (umask 077; { cat data/bundle.env; echo "NOMINATIM_PASSWORD=$NOMINATIM_PASSWORD"; } >"$tmp")
    mv "$tmp" .env
}

swap_in_next() {
    # data/next becomes data; the old build is kept in data/previous until
    # the next refresh. Each step is a rename inside data/.
    rm -rf data/previous
    mkdir data/previous
    local item name
    for item in data/* data/.[!.]*; do
        [ -e "$item" ] || continue
        name=$(basename "$item")
        case "$name" in next|previous) continue ;; esac
        mv "$item" data/previous/
    done
    for item in data/next/* data/next/.[!.]*; do
        [ -e "$item" ] || continue
        mv "$item" data/
    done
    rmdir data/next
}

# A config edited since the last run is checked again, and the stages that
# depend on it (style, server config) are rebuilt. A new state needs a full
# rebuild, which only --refresh does.
config_sum=$(sha256sum "$CONFIG_FILE" | cut -d ' ' -f 1)
sum_file="$SETUP_DATA/.config-sha256"
if [ -f "$sum_file" ] && [ "$(cat "$sum_file")" != "$config_sum" ]; then
    echo "$config changed since the last run: checking it and rebuilding the map style and server config."
    rm -f "$SETUP_DATA/.done-prepare" "$SETUP_DATA/.done-www" "$SETUP_DATA/.done-finalize"
fi

total=$SECONDS
for stage in prepare download routing tiles www search finalize; do
    run_stage "$stage"
    if [ "$stage" = prepare ]; then
        built_state=$(cat "$SETUP_DATA/.done-download" 2>/dev/null || true)
        state=$(bundle_value STATE)
        if [ -n "$built_state" ] && [ "$built_state" != "$state" ]; then
            rm -f "$SETUP_DATA/.done-prepare"
            die "the state changed from $built_state to $state. Build the new state with: ./setup.sh --refresh"
        fi
    elif [ "$stage" = download ] && [ ! -s "$SETUP_DATA/.done-download" ]; then
        bundle_value STATE >"$SETUP_DATA/.done-download"
    fi
done
echo "$config_sum" >"$sum_file"

if [ "$refresh" = 1 ]; then
    swap_in_next
    SETUP_DATA=./data
fi
write_env

domain=$(bundle_value SITE_ADDRESS)
echo
echo "Setup done in $((SECONDS - total)) s."
if [ "$refresh" = 1 ]; then
    echo "Load the new build with: docker compose up -d --force-recreate"
    echo "(the previous build is kept in data/previous until the next refresh)"
else
    echo "Start the server with: docker compose up -d"
fi
echo "Then check https://$domain/status"
