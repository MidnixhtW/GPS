#!/bin/sh
# Photon would log queries; all output is discarded. Health comes from HTTP.
exec java -Xmx"${PHOTON_HEAP:-1500m}" -jar /opt/photon.jar serve -data-dir /data/photon -listen-ip 0.0.0.0 -listen-port 2322 >/dev/null 2>&1
