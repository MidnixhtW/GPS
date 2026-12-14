#!/usr/bin/env bash
# Builds a .pnpack (spec §7.2) for offline transfer: a plain ustar of manifest.json, manifest.json.sig, then each
# phone file under its asset name, downloaded from a published pack and checked against the manifest.
#
#   make-pnpack.sh <manifest-url> <out.pnpack>
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
[ $# -eq 2 ] || { echo "usage: make-pnpack.sh <manifest-url> <out.pnpack>" >&2; exit 2; }
url="$1"; out="$2"
base="${url%/*}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fetch() { curl -fsSL --retry 3 -A PrivateNav -o "$2" "$1"; }
fetch "$url" "$tmp/manifest.json"
fetch "$url.sig" "$tmp/manifest.json.sig"
python3 -I "$here/pack_files.py" urls "$tmp/manifest.json" --phone | while read -r name; do
    fetch "$base/$name" "$tmp/$name"
done
python3 -I "$here/pack_files.py" verify "$tmp/manifest.json" "$tmp" --phone >/dev/null \
    || { echo "make-pnpack: a downloaded file doesn't match the manifest" >&2; exit 1; }
python3 -I "$here/pack_files.py" pnpack "$tmp/manifest.json" "$tmp" "$out"
echo "make-pnpack: $out ($(wc -c < "$out" | tr -d ' ') bytes)"
