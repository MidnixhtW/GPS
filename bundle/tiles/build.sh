#!/bin/sh
# Setup only: build <state>.pmtiles from the extract. --download fetches
# Natural Earth and OSM water/land polygons (cached in $DATA/planetiler).
# The pack pipeline also sets POLYGON (clip to a .poly) and OUTPUT (where the
# .pmtiles goes); without them the bundle's defaults are unchanged.
set -eu
: "${STATE:?STATE is not set; run ./setup.sh}"
DATA="${DATA:-/data}"
OUTPUT="${OUTPUT:-$DATA/www/tiles/$STATE.pmtiles}"
mkdir -p "$(dirname "$OUTPUT")" "$DATA/planetiler/out"
set -- --osm_path="$DATA/extract.osm.pbf"
if [ -n "${POLYGON:-}" ]; then
    set -- "$@" --polygon="$POLYGON"
fi
java -Xmx"${TILES_HEAP:-3g}" -jar /opt/basemap.jar \
    "$@" \
    --output="$DATA/planetiler/out/$STATE.pmtiles" \
    --download --download_dir="$DATA/planetiler/sources" \
    --tmpdir="$DATA/planetiler/tmp" \
    --force
rm -rf "$DATA/planetiler/tmp"
# Planetiler picks the format from the extension, so build elsewhere and move.
mv "$DATA/planetiler/out/$STATE.pmtiles" "$OUTPUT"
