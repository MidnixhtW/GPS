#!/usr/bin/env bash
# Private Nav hub-only server setup (spec §7.1). Writes data/hub/hub.toml and .env:
#   ./setup.sh                 set up, or refresh after editing hub-only.toml
#   ./setup.sh --config FILE   use another config file (default hub-only.toml)
# Needs curl, python3 (3.11 or newer) and OpenSSL 3. Runs no container itself.
set -euo pipefail

usage() { sed -n '2,4s/^# \{0,1\}//p' "$0"; }

cd "$(dirname "$0")"
here=$(pwd -P)
tools="$here/../../tools"

config=hub-only.toml
while [ $# -gt 0 ]; do
    case "$1" in
        --config) [ $# -ge 2 ] || { usage >&2; exit 2; }; config=$2; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "setup.sh: unknown argument: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

die() { echo "setup.sh: $*" >&2; exit 1; }

[ -f "$config" ] || die "$config not found. Copy hub-only.example.toml to hub-only.toml, edit it, then run ./setup.sh again."
for tool in curl python3 openssl; do
    command -v "$tool" >/dev/null 2>&1 || die "$tool is not installed (see README.md)."
done
python3 -c 'import sys; sys.exit(sys.version_info < (3, 11))' || die "python3 is older than 3.11 (see README.md)."
# tools/pack-key.sh checks signatures with OpenSSL 3; an older one is named here rather than read as a bad signature.
case "$(openssl version)" in
    "OpenSSL 3"*|"OpenSSL 4"*) ;;
    *) die "OpenSSL 3 or newer is needed to check the packs' signatures (found: $(openssl version)); see README.md." ;;
esac

helper() { python3 -I "$here/hub_only.py" "$@"; }

# The config, checked; every value printed has no spaces or quotes.
values=$(helper config "$config") || exit 2
value() { printf '%s\n' "$values" | sed -n "s/^$1=//p"; }
DOMAIN=$(value DOMAIN)
PACK=$(value PACK)
ACME_EMAIL=$(value ACME_EMAIL)
CATALOG=$(value CATALOG)
MIRROR=$(value MIRROR)

# The pack signing key's public half. PN_PACK_PUBKEY names another key file: it exists for the automated tests only
# (they sign a fixture catalog with a throwaway key); never set it for a real server.
pubkey="${PN_PACK_PUBKEY:-$here/pack-public-key.json}"
helper key "$pubkey" 2>/dev/null \
    || die "no pack signing key yet: $pubkey is the placeholder, so no catalog can be verified. The project owner's public key comes with a later release of this bundle (spec §9)."

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fetch() { curl -fsSL --retry 3 -A PrivateNav -o "$2" "$1"; }
# Exit 1: a bad signature. Any other failure means the check itself couldn't run, which is said as such and stops.
verify() {
    local rc=0 err
    err=$("$tools/pack-key.sh" verify "$pubkey" "$1" 2>&1 >/dev/null) || rc=$?
    [ "$rc" = 0 ] && return 0
    [ "$rc" = 1 ] && return 1
    die "couldn't check the signature of ${1##*/}: ${err:-pack-key.sh failed}"
}

echo "==> catalog"
fetch "$CATALOG" "$tmp/catalog.json" || die "could not download the pack catalog"
fetch "$CATALOG.sig" "$tmp/catalog.json.sig" || die "could not download the pack catalog's signature"
verify "$tmp/catalog.json" || die "the pack catalog's signature does not verify; nothing written"
manifest_url=$(helper manifest-url "$tmp/catalog.json" "$CATALOG" "$PACK") || exit 1

echo "==> manifest of $PACK"
fetch "$manifest_url" "$tmp/manifest.json" || die "could not download the manifest of $PACK"
fetch "$manifest_url.sig" "$tmp/manifest.json.sig" || die "could not download the manifest's signature"
verify "$tmp/manifest.json" || die "the manifest of $PACK does not verify; nothing written"

mirror_flag=()
[ "$MIRROR" = 1 ] && mirror_flag=(--mirror)
helper hub-toml "$config" "$tmp/manifest.json" "$pubkey" "$CATALOG" ${mirror_flag[@]+"${mirror_flag[@]}"} > "$tmp/hub.toml" || exit 1

# The optional mirror: a full copy of the catalog and its packs, every file checked against its manifest. A failed
# copy keeps the previous one.
mkdir -p pack-mirror
if [ "$MIRROR" = 1 ]; then
    echo "==> pack mirror"
    rm -rf pack-mirror.new
    "$tools/mirror-packs.sh" "$CATALOG" pack-mirror.new || { rm -rf pack-mirror.new; die "copying the packs for the mirror failed; the previous mirror is kept"; }
    if [ ! -f pack-mirror.new/packs/catalog.json ] || ! verify pack-mirror.new/packs/catalog.json; then
        rm -rf pack-mirror.new
        die "the mirrored catalog is not where phones will look for it (packs/catalog.json), or does not verify"
    fi
    rm -rf pack-mirror.old
    mv pack-mirror pack-mirror.old
    mv pack-mirror.new pack-mirror
    rm -rf pack-mirror.old
elif [ -n "$(ls -A pack-mirror)" ]; then
    # Turned off: nothing stale is served.
    rm -rf pack-mirror
    mkdir pack-mirror
fi

# hub.toml holds no secret (no feed keys on a hub-only server); the hub (uid 10001) must read it.
mkdir -p data/hub
install -m 0644 "$tmp/hub.toml" data/hub/hub.toml.tmp
mv data/hub/hub.toml.tmp data/hub/hub.toml

(umask 077; printf 'SITE_ADDRESS=%s\nACME_EMAIL=%s\n' "$DOMAIN" "$ACME_EMAIL" > .env.tmp)
if [ "$(id -u)" = 0 ] && [ -n "${SUDO_UID:-}" ]; then
    chown "$SUDO_UID:${SUDO_GID:-$SUDO_UID}" .env.tmp
fi
mv .env.tmp .env

echo
echo "Setup done: data/hub/hub.toml covers the $PACK pack's area."
echo "Start the hub with: docker compose up -d"
echo "Then check https://$DOMAIN/status"
