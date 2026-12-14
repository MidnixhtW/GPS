#!/usr/bin/env bash
# Private Nav server setup. Builds everything the server needs into ./data:
#   ./setup.sh                 first build (re-running skips finished stages)
#   ./setup.sh --refresh       rebuild into data/next, then swap it in
#   ./setup.sh --config FILE   use another config file (default private-nav.toml)
# Run it as the user who runs `docker compose` (a docker-group user, or root
# through sudo). Everything that moves or deletes build files runs as root
# inside the setup containers, so either works.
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

if grep -q '^[[:space:]]*api_key' "$CONFIG_FILE" && [ -n "$(find "$CONFIG_FILE" -perm /044)" ]; then
    echo "setup.sh: warning: $config holds your feed api_key and other users on this server can read it. Run: chmod 600 $config" >&2
fi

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
    TILES_HEAP=$(bundle_value TILES_HEAP)
    export STATE TILES_HEAP
    compose run --rm tiles
}

nominatim_volume() { echo "private-nav_nominatim_db"; }

stop_nominatim() {
    compose rm -sfv nominatim >/dev/null 2>&1 || true
    docker volume rm -f "$(nominatim_volume)" >/dev/null 2>&1 || true
}

stage_search() {
    local waited=0 limit=$((6 * 3600)) poll=${SETUP_POLL_SECONDS:-60}
    PHOTON_IMPORT_HEAP=$(bundle_value PHOTON_IMPORT_HEAP)
    export PHOTON_IMPORT_HEAP
    # Start from an empty database every time.
    compose rm -sfv nominatim >/dev/null
    docker volume rm -f "$(nominatim_volume)" >/dev/null
    # Nominatim holds gigabytes of RAM and disk: never leave it running when
    # this stage stops early (an error, Ctrl-C, a closed terminal).
    trap stop_nominatim EXIT
    trap 'echo; echo "setup.sh: interrupted; stopping Nominatim" >&2; exit 130' INT TERM HUP
    compose up -d nominatim
    printf '    waiting for the Nominatim import (this takes a while)'
    until compose exec -T nominatim sudo -u nominatim \
            nominatim admin --check-database --project-dir /nominatim >/dev/null 2>&1; do
        if [ -z "$(compose ps -q --status running nominatim)" ]; then
            echo
            die "Nominatim stopped during its import. Its logs are off; to see why, run the import in the foreground: docker compose --profile setup up nominatim (Ctrl-C to stop it), then run ./setup.sh again."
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
    trap - EXIT INT TERM HUP
    stop_nominatim
}

write_env() {
    # .env for `docker compose up -d`: Caddy settings, heap sizes and the setup
    # password. It belongs to whoever ran setup, also through sudo, so the
    # same user can then run `docker compose`.
    local tmp=.env.tmp
    (umask 077; { cat data/bundle.env; echo "NOMINATIM_PASSWORD=$NOMINATIM_PASSWORD"; } >"$tmp")
    if [ "$(id -u)" = 0 ] && [ -n "${SUDO_UID:-}" ]; then
        chown "$SUDO_UID:${SUDO_GID:-$SUDO_UID}" "$tmp"
    fi
    mv "$tmp" .env
}

swap_in_next() {
    # data/next becomes data; the old build is kept in data/previous until
    # the next refresh. Runs as root in the builder container (build files
    # are root-owned), renames only, and resumes if interrupted.
    env SETUP_DATA=./data docker compose --profile setup run --rm builder swap --config /config.toml --data /data
}

PACK_CATALOG=https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json

# The optional pack mirror (pack_mirror = true): a full copy of the catalog and its packs in ./pack-mirror, which
# Caddy serves under /packs/. Copied again on every run; a failed copy keeps the previous one. Every file is checked
# against its manifest (tools/mirror-packs.sh), and the catalog's and every manifest's signature against the pack
# signing key, as the hub-only setup does; phones verify every pack again themselves, whoever serves it.
# PN_PACK_PUBKEY names another key file: it exists for the automated tests only; never set it for a real server.
PACK_KEY="${PN_PACK_PUBKEY:-hub-only/pack-public-key.json}"

# With pack_mirror = true, what the mirror needs is checked with the config, before any long build stage: the pack
# signing key (not the placeholder) and OpenSSL 3, which tools/pack-key.sh needs to check signatures.
check_pack_mirror() {
    [ "$(sed -n 's/^PACK_MIRROR=//p' "$1" | tail -n 1)" = 1 ] || return 0
    grep -Eqs '"public_key"[[:space:]]*:[[:space:]]*"[A-Za-z0-9+/]{43}="' "$PACK_KEY" \
        || die "pack_mirror needs the pack signing key to check what it copies, and $PACK_KEY is still the placeholder. The project owner's public key comes with a later release of this bundle (spec §9). Turn pack_mirror off, or wait for that release."
    command -v openssl >/dev/null 2>&1 || die "pack_mirror needs OpenSSL 3 or newer to check the packs' signatures, and openssl is not installed."
    case "$(openssl version)" in
        "OpenSSL 3"*|"OpenSSL 4"*) ;;
        *) die "pack_mirror needs OpenSSL 3 or newer to check the packs' signatures (found: $(openssl version)). Install it, or turn pack_mirror off." ;;
    esac
}

pack_mirror() {
    mkdir -p pack-mirror
    if [ "$(sed -n 's/^PACK_MIRROR=//p' data/bundle.env | tail -n 1)" != 1 ]; then
        if [ -n "$(ls -A pack-mirror)" ]; then
            rm -rf pack-mirror
            mkdir pack-mirror
        fi
        return
    fi
    check_pack_mirror data/bundle.env
    local key="$PACK_KEY"
    echo "==> pack mirror"
    rm -rf pack-mirror.new
    ../tools/mirror-packs.sh "$PACK_CATALOG" pack-mirror.new \
        || { rm -rf pack-mirror.new; die "copying the packs for the mirror failed; the previous mirror is kept"; }
    [ -f pack-mirror.new/packs/catalog.json ] \
        || { rm -rf pack-mirror.new; die "the mirrored catalog is not at packs/catalog.json, where the hub says it is"; }
    local f rc err
    while IFS= read -r f; do
        # pack-key.sh exits 1 for a bad signature, 2 when it can't check at all (no OpenSSL 3, an unreadable key).
        rc=0
        err=$(../tools/pack-key.sh verify "$key" "$f" 2>&1 >/dev/null) || rc=$?
        if [ "$rc" = 1 ]; then
            rm -rf pack-mirror.new
            die "the mirrored ${f#pack-mirror.new/} does not verify; the previous mirror is kept"
        elif [ "$rc" != 0 ]; then
            rm -rf pack-mirror.new
            die "couldn't check the mirrored ${f#pack-mirror.new/}: ${err:-pack-key.sh failed}; the previous mirror is kept"
        fi
    done < <(printf '%s\n' pack-mirror.new/packs/catalog.json; find pack-mirror.new -name manifest.json | sort)
    rm -rf pack-mirror.old
    mv pack-mirror pack-mirror.old
    mv pack-mirror.new pack-mirror
    rm -rf pack-mirror.old
}

finish() {
    domain=$(sed -n 's/^SITE_ADDRESS=//p' data/bundle.env | tail -n 1)
    echo
    echo "Setup done in $((SECONDS - total)) s."
    if [ "$refresh" = 1 ]; then
        echo "Load the new build with: docker compose up -d --force-recreate"
        echo "(the previous build is kept in data/previous until the next refresh)"
    else
        echo "Start the server with: docker compose up -d"
    fi
    echo "Then check https://$domain/status"
}

total=$SECONDS

# A refresh that stopped while swapping builds is finished before anything
# else; nothing is built on top of a half-swapped data/.
if [ -e data/.swap-in-progress ]; then
    [ "$refresh" = 1 ] || die "a refresh was interrupted while swapping in the new build. Finish it with: ./setup.sh --refresh"
    echo "==> swap (finishing an interrupted refresh)"
    swap_in_next
    write_env
    finish
    exit 0
fi

# A config edited since the last run is checked again, and the stages that
# depend on it (style, server config) are rebuilt. A new state needs a full
# rebuild, which only --refresh does.
config_sum=$(sha256sum "$CONFIG_FILE" | cut -d ' ' -f 1)
sum_file="$SETUP_DATA/.config-sha256"
if [ -f "$sum_file" ] && [ "$(cat "$sum_file")" != "$config_sum" ]; then
    echo "$config changed since the last run: checking it and rebuilding the map style and server config."
    rm -f "$SETUP_DATA/.done-prepare" "$SETUP_DATA/.done-www" "$SETUP_DATA/.done-finalize"
fi

for stage in prepare download routing tiles www search finalize; do
    run_stage "$stage"
    if [ "$stage" = prepare ]; then
        check_pack_mirror "$SETUP_DATA/bundle.env"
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
    echo "==> swap"
    swap_in_next
    SETUP_DATA=./data
fi
write_env
pack_mirror
finish
