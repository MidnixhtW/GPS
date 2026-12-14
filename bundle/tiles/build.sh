#!/bin/sh
# Setup only: build <state>.pmtiles from the extract. --download fetches
# Natural Earth and OSM water/land polygons (cached in /data/planetiler).
set -eu
: "${STATE:?STATE is not set; run ./setup.sh}"
mkdir -p /data/www/tiles /data/planetiler/out
java -Xmx"${TILES_HEAP:-3g}" -jar /opt/basemap.jar \
    --osm_path=/data/extract.osm.pbf \
    --output=/data/planetiler/out/"${STATE}".pmtiles \
    --download --download_dir=/data/planetiler/sources \
    --tmpdir=/data/planetiler/tmp \
    --force
rm -rf /data/planetiler/tmp
# Planetiler picks the format from the extension, so build elsewhere and move.
mv /data/planetiler/out/"${STATE}".pmtiles /data/www/tiles/"${STATE}".pmtiles
