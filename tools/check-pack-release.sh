#!/usr/bin/env bash
# Owner step 3 of publishing a pack (spec §9), optional: download every asset of release <tag> and re-hash it
# against the release's manifest.json (sizes and SHA-256, and the unpacked SHA-256 of gzip files).
#
#   check-pack-release.sh <tag>
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
GH="${GH:-gh}"
[ $# -eq 1 ] || { echo "usage: check-pack-release.sh <tag>" >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$GH" release download "$1" --dir "$tmp"
[ -f "$tmp/manifest.json" ] || { echo "check-pack-release: $1 has no manifest.json" >&2; exit 1; }
if python3 -I "$here/pack_files.py" verify "$tmp/manifest.json" "$tmp"; then
    echo "check-pack-release: every asset of $1 matches its manifest"
else
    echo "check-pack-release: $1 has assets that don't match its manifest" >&2
    exit 1
fi
