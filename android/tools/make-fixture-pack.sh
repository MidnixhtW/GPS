#!/usr/bin/env bash
# Builds the androidTest fixture pack (spec §15.6) from bundle/tests/fixtures/sample.osm:
#   app/src/androidTest/assets/fixture-pack/fixture.pnpack    the pack, importable with PackInstaller.importTar
#   app/src/androidTest/assets/fixture-pack/test-key.json     the public key that signed it (key made here, then dropped)
#   app/src/androidTest/assets/fixture-pack/expected-route.json  the same trip routed by pyvalhalla (server mode)
# and app/src/test/resources/valhalla-osrm-response.json, that route's OSRM-format reply (LocalRouteProviderTest).
# The routing tiles, traffic file and admin areas come from privatenav_setup.routing.build_routing, as the server
# bundle builds them; search.sqlite and data.sqlite are small real databases from packs/schema; the other roles are tiny
# placeholders (Task 35 switches this to the full pipeline).
# Usage: tools/make-fixture-pack.sh   (from android/; needs bundle/tests/.venv)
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
PATH="$(dirname "$py"):$PATH" PYTHONPATH="$repo/bundle/builder" "$py" -I - "$repo" "$out" "$android/app/src/test/resources" "$work" <<'PY'
import base64, gzip, hashlib, io, json, sys, tarfile
from pathlib import Path

sys.path.insert(0, sys.argv[1] + "/bundle/builder")
import osmium
import valhalla
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from privatenav_setup.routing import build_routing

repo, out, res, work = (Path(a) for a in sys.argv[1:5])
ID, NAME, VERSION = "fixture", "Fixture", "2026-12-14"
BUILT = VERSION + "T04:00:00Z"
FROM, TO = (33.7500, -84.3900), (33.7500, -84.3800)  # way 100 (South Ave), node 1 to node 3

# sample.osm as PBF, the way the bundle's conftest.sample_pbf does it.
pbf = work / "sample.osm.pbf"
header = osmium.io.Header()
header.set("osmosis_replication_timestamp", "2026-12-13T21:00:00Z")
with osmium.SimpleWriter(str(pbf), header=header) as w:
    for obj in osmium.FileProcessor(str(repo / "bundle/tests/fixtures/sample.osm")):
        w.add(obj)
config = build_routing(pbf, work / "data")
vdir = work / "data" / "valhalla"

# The reference route: server mode (pyvalhalla, the same engine and tiles).
actor = valhalla.Actor(str(config))
req = {"locations": [{"lat": FROM[0], "lon": FROM[1]}, {"lat": TO[0], "lon": TO[1]}], "costing": "auto",
       "units": "kilometers", "format": "osrm", "directions_type": "instructions"}
reply = json.loads(actor.route(json.dumps(req)))
distance = reply["routes"][0]["distance"]
(res / "valhalla-osrm-response.json").write_text(json.dumps(reply, indent=1, sort_keys=True) + "\n")

def poly(w, s, e, n):
    return {"type": "Polygon", "coordinates": [[[w, s], [e, s], [e, n], [w, n], [w, s]]]}

style_tar = io.BytesIO()
with tarfile.open(fileobj=style_tar, mode="w", format=tarfile.USTAR_FORMAT) as t:
    body = json.dumps({"version": 8, "sources": {}, "layers": []}).encode()
    info = tarfile.TarInfo("style.json"); info.size = len(body); info.mtime = 0
    t.addfile(info, io.BytesIO(body))

def schema_db(name, fill):
    """A real database from the shared schema (packs/schema/<name>.sql), as the install check opens it."""
    import sqlite3
    path = work / f"{name}.sqlite"
    db = sqlite3.connect(path)
    db.executescript((repo / f"packs/schema/{name}.sql").read_text())
    db.execute("INSERT INTO meta(k, v) VALUES ('format', '1'), ('version', ?)", (VERSION,))
    fill(db)
    db.commit(); db.execute("VACUUM"); db.close()
    return path.read_bytes()

def fill_search(db):
    # Two rows on sample.osm's streets, for the on-device search check (LocalSearchDeviceTest).
    rows = [(1, "South Ave", None, "South Ave", "Fixture", "street", "Street", 33.75, -84.385, 0.0, "south avenue"),
            (2, "Fixture Cafe", None, None, "Fixture", "poi", "Cafe", 33.751, -84.386, 0.0, None)]
    db.executemany("INSERT INTO entries(id, name, housenumber, street, city, kind, category, lat, lon, weight, alt) "
                   "VALUES (?,?,?,?,?,?,?,?,?,?,?)", rows)
    db.executemany("INSERT INTO abbreviations(short, long) VALUES (?, ?)", [("ave", "avenue"), ("st", "street")])
    db.execute("INSERT INTO entries_fts(entries_fts) VALUES ('rebuild')")

search_db = schema_db("search", fill_search)
data_db = schema_db("data", lambda db: None)
roles = [
    ("routing", "valhalla/tiles.tar", (vdir / "tiles.tar").read_bytes(), True),
    ("traffic", "valhalla/traffic.tar", (vdir / "traffic.tar").read_bytes(), True),
    ("admins", "valhalla/admins.sqlite", (vdir / "admins.sqlite").read_bytes(), True),
    ("tiles", "tiles.pmtiles", b"placeholder", False),
    ("search", "search.sqlite", search_db, False),
    ("data", "data.sqlite", data_db, False),
    ("style", "style.tar", style_tar.getvalue(), False),
    ("license", "LICENSE-DATA.txt", b"(c) OpenStreetMap contributors (ODbL). Test fixture.\n", False),
]
sha = lambda b: hashlib.sha256(b).hexdigest()
files, assets = [], []
for role, name, raw, gz in roles:
    url = f"{ID}-{name.replace('/', '-')}" + (".gz" if gz else "")
    pub = gzip.compress(raw, mtime=0) if gz else raw
    f = {"role": role, "name": name, "url": url, "bytes": len(pub), "sha256": sha(pub), "compression": "gzip" if gz else "none"}
    if gz:
        f.update({"unpacked_bytes": len(raw), "unpacked_sha256": sha(raw)})
    files.append(f)
    assets.append((url, pub))

manifest = {
    "format": 1, "id": ID, "name": NAME, "version": VERSION, "built_at": BUILT, "osm_timestamp": "2026-12-13T21:00:00Z",
    "pipeline_commit": "fixture", "valhalla_version": valhalla.__version__,
    "coverage": poly(-84.395, 33.745, -84.375, 33.765), "routing_area": poly(-84.40, 33.74, -84.37, 33.77),
    "features": {"camera_alerts": False},
    # The install check routes this pair (PackProbe); no segments, as the fixture has no traffic keys.
    "probe": {"from": list(FROM), "to": list(TO), "segments": []},
    "attribution": "(c) OpenStreetMap contributors (ODbL).", "files": files,
}
mbytes = (json.dumps(manifest, indent=1) + "\n").encode()
key = Ed25519PrivateKey.generate()  # runtime key: only its public half is kept
sig = (json.dumps({"alg": "ed25519", "key_id": "fixture-test", "sig": base64.b64encode(key.sign(mbytes)).decode()}) + "\n").encode()
pub = base64.b64encode(key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)).decode()
del key

with tarfile.open(out / "fixture.pnpack", mode="w", format=tarfile.USTAR_FORMAT) as t:
    for name, body in [("manifest.json", mbytes), ("manifest.json.sig", sig)] + assets:
        info = tarfile.TarInfo(name); info.size = len(body); info.mtime = 0
        t.addfile(info, io.BytesIO(body))
(out / "test-key.json").write_text(json.dumps({"key_id": "fixture-test", "public_key": pub, "label": "Fixture pack test key"}, indent=1) + "\n")
(out / "expected-route.json").write_text(json.dumps(
    {"from": list(FROM), "to": list(TO), "distance_m": distance, "source": "pyvalhalla " + valhalla.__version__ + ", sample.osm way 100"},
    indent=1) + "\n")
print(f"fixture pack: {(out / 'fixture.pnpack').stat().st_size} bytes, reference route {distance:.1f} m")
PY
du -sh "$out"
