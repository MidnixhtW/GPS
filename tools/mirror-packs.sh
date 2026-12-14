#!/usr/bin/env bash
# Copies a pack catalog and everything it lists to <dest-dir> (spec §7.1, pack mirrors): catalog.json and its
# signature, then for each pack manifest.json, manifest.json.sig and every file of the manifest (the hub's segment
# list too, so a hub can read it from the mirror). Relative paths are kept, so the catalog's relative manifest links
# still work when <dest-dir> is served. Every file is checked against its manifest; any mismatch exits 1.
#
#   mirror-packs.sh <catalog-url> <dest-dir>
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
[ $# -eq 2 ] || { echo "usage: mirror-packs.sh <catalog-url> <dest-dir>" >&2; exit 2; }
url="$1"; dest="$2"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fetch() { mkdir -p "$(dirname "$2")"; curl -fsSL --retry 3 -A PrivateNav -o "$2" "$1"; }
fetch "$url" "$tmp/catalog.json"
fetch "$url.sig" "$tmp/catalog.json.sig"
python3 -I "$here/pack_files.py" mirror-plan "$url" "$tmp/catalog.json" > "$tmp/plan"
bad=0
while read -r kind a b; do
    case "$kind" in
        catalog)
            mkdir -p "$dest/$(dirname "$a")"
            cp "$tmp/catalog.json" "$dest/$a"
            cp "$tmp/catalog.json.sig" "$dest/$a.sig"
            ;;
        manifest)
            dir="$dest/$(dirname "$b")"
            fetch "$a" "$dest/$b"
            fetch "$a.sig" "$dest/$b.sig"
            while read -r name; do
                fetch "${a%/*}/$name" "$dir/$name"
            done < <(python3 -I "$here/pack_files.py" urls "$dest/$b")
            python3 -I "$here/pack_files.py" verify "$dest/$b" "$dir" >/dev/null || { echo "mirror-packs: $b: files don't match" >&2; bad=1; }
            ;;
    esac
done < "$tmp/plan"
[ "$bad" = 0 ] || exit 1
echo "mirror-packs: $(grep -c '^manifest' "$tmp/plan") packs mirrored into $dest"
