#!/usr/bin/env bash
# Builds the androidTest fixture pack (spec §15.6) with the pack pipeline itself (plan Task 35):
#   python -m privatenav_setup.pack build --definition fixture --tiles-stub   (bundle/tests/fixtures/pack-fixture.toml:
#   sample.osm, places.osm and search.osm; stub tiles; the stand-in fonts and sprites of bundle/tests/packfixtures.py)
# then signs manifest.json with a key made here and dropped, and packs the phone files in .pnpack order
# (tools/pack_files.py pnpack, as tools/make-pnpack.sh does). Writes:
#   app/src/androidTest/assets/fixture-pack/fixture.pnpack       the pack, importable with PackInstaller.importTar
#   app/src/androidTest/assets/fixture-pack/test-key.json        the public key that signed it (the private key is never written)
#   app/src/androidTest/assets/fixture-pack/expected-route.json  a trip on the pack's tiles routed by pyvalhalla (server mode)
# and app/src/test/resources/valhalla-osrm-response.json, that route's OSRM-format reply (LocalRouteProviderTest).
# Usage: tools/make-fixture-pack.sh   (from anywhere; needs bundle/tests/.venv and osmium-tool)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
android="$(dirname "$here")"
repo="$(dirname "$android")"
py="$repo/bundle/tests/.venv/bin/python"
[ -x "$py" ] || { echo "missing $py: create the bundle test venv first" >&2; exit 2; }
out="$android/app/src/androidTest/assets/fixture-pack"
mkdir -p "$out" "$android/app/src/test/resources"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# packfixtures and conftest live in bundle/tests; run from there so they import.
cd "$repo/bundle/tests"
PATH="$(dirname "$py"):$PATH" "$py" - "$repo" "$out" "$android/app/src/test/resources" "$work" <<'PY'
import json, subprocess, sys
from pathlib import Path

import valhalla
from packfixtures import build_fixture_pack, sign_with_runtime_key

repo, out, res, work = (Path(a) for a in sys.argv[1:5])
FROM, TO = (33.7500, -84.3900), (33.7500, -84.3800)  # sample.osm way 100 (South Ave), node 1 to node 3

manifest = build_fixture_pack(work / "dist", work / "work")
key = sign_with_runtime_key(manifest)
subprocess.run([sys.executable, "-I", str(repo / "tools/pack_files.py"), "pnpack", str(manifest), str(manifest.parent),
                str(out / "fixture.pnpack")], check=True)
(out / "test-key.json").write_text(json.dumps(key, indent=1) + "\n")

# The reference route: server mode (pyvalhalla, the same engine and the pack's own tiles).
actor = valhalla.Actor(str(work / "work/data/valhalla/valhalla.json"))
req = {"locations": [{"lat": FROM[0], "lon": FROM[1]}, {"lat": TO[0], "lon": TO[1]}], "costing": "auto",
       "units": "kilometers", "format": "osrm", "directions_type": "instructions"}
reply = json.loads(actor.route(json.dumps(req)))
distance = reply["routes"][0]["distance"]
(res / "valhalla-osrm-response.json").write_text(json.dumps(reply, indent=1, sort_keys=True) + "\n")
(out / "expected-route.json").write_text(json.dumps(
    {"from": list(FROM), "to": list(TO), "distance_m": distance,
     "source": "pyvalhalla " + valhalla.__version__ + ", sample.osm way 100, pipeline fixture pack"}, indent=1) + "\n")
print(f"fixture pack: {(out / 'fixture.pnpack').stat().st_size} bytes, reference route {distance:.1f} m")
PY
du -sh "$out"
