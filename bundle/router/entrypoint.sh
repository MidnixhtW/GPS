#!/bin/sh
# Valhalla prints every request line (with coordinates) to stdout even with
# logging off, so all of its output is discarded. Health comes from HTTP.
exec "${VALHALLA_SERVICE:-valhalla_service}" "${VALHALLA_CONFIG:-/data/valhalla/valhalla.json}" "${ROUTER_THREADS:-2}" >/dev/null 2>&1
