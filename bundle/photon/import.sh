#!/bin/sh
# Setup only: build the Photon database from the temporary Nominatim
# database, then swap it in atomically.
set -eu
rm -rf /data/photon-next
java -Xmx"${PHOTON_HEAP:-3g}" -jar /opt/photon.jar import \
    -data-dir /data/photon-next \
    -host nominatim -port 5432 -database nominatim -user nominatim \
    -password "$NOMINATIM_PASSWORD" \
    -languages en -country-codes us
rm -rf /data/photon-previous
if [ -d /data/photon ]; then mv /data/photon /data/photon-previous; fi
chown -R 10003:10003 /data/photon-next
mv /data/photon-next /data/photon
rm -rf /data/photon-previous
