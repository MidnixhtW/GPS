#!/usr/bin/env bash
# Owner step 5 of publishing a pack (spec §9): write the new catalog.json for a pack release.
#
#   update-catalog.sh <tag> [--catalog <path>] [--out <path>] [--app-snapshot] [--force]
# --force lets a pack step back to an older version (refused by default: the app's anti-rollback would refuse it).
#
# Reads manifest.json of release <tag> (pack-<id>-<version>, usually still a draft) with `gh release download`, and
# the current catalog from --catalog or, by default, the `packs` release (none yet: a new catalog). Writes the new
# catalog to --out (default ./catalog.json). Sign it with pack-key.sh sign, then upload catalog.json and
# catalog.json.sig to the `packs` release. --app-snapshot also copies it to
# android/app/src/main/assets/packs-catalog.json (names and sizes for onboarding; spec §15.1).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
repo="$(dirname "$here")"
GH="${GH:-gh}"

[ $# -ge 1 ] || { echo "usage: update-catalog.sh <tag> [--catalog <path>] [--out <path>] [--app-snapshot] [--force]" >&2; exit 2; }
tag="$1"; shift
catalog=""; out="catalog.json"; snapshot=0; force=()
while [ $# -gt 0 ]; do
    case "$1" in
        --catalog) catalog="$2"; shift 2 ;;
        --out) out="$2"; shift 2 ;;
        --app-snapshot) snapshot=1; shift ;;
        --force) force=(--force); shift ;;
        *) echo "unknown option $1" >&2; exit 2 ;;
    esac
done
case "$tag" in
    pack-*-[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]*) ;;
    *) echo "update-catalog: $tag is not a pack release tag (pack-<id>-<YYYY-MM-DD>)" >&2; exit 2 ;;
esac

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$GH" release download "$tag" --pattern manifest.json --dir "$tmp"
args=()
if [ -n "$catalog" ]; then
    args=(--catalog "$catalog")
elif "$GH" release download packs --pattern catalog.json --dir "$tmp/current" 2>/dev/null; then
    args=(--catalog "$tmp/current/catalog.json")
else
    echo "update-catalog: no catalog on the packs release yet; starting a new one" >&2
fi
id="$(python3 -I -c 'import json,sys; m=json.load(open(sys.argv[1])); print(m["id"] + "-" + m["version"])' "$tmp/manifest.json")"
[ "pack-$id" = "$tag" ] || { echo "update-catalog: $tag holds the manifest of pack-$id" >&2; exit 1; }
PYTHONPATH="$repo/bundle/builder" python3 -m privatenav_setup.pack catalog-update ${args[@]+"${args[@]}"} ${force[@]+"${force[@]}"} \
    --manifest "$tmp/manifest.json" --manifest-ref "../$tag/manifest.json" --out "$out"
if [ "$snapshot" = 1 ]; then
    cp "$out" "$repo/android/app/src/main/assets/packs-catalog.json"
    echo "app snapshot: android/app/src/main/assets/packs-catalog.json"
fi
echo "next: tools/pack-key.sh sign <keydir> $out, then upload $out and $out.sig to the packs release"
