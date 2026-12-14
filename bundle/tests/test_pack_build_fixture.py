"""The whole pack CLI on the fixture definition (plan Task 32, spec §7.2, §11)."""

import base64
import gzip
import hashlib
import json
import shutil
import subprocess

import jsonschema
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

from conftest import REPO
from packfixtures import build_fixture_pack
from privatenav_setup.pack import sign
from privatenav_setup.pack.catalog import sizes, update_catalog

SCHEMA = json.loads((REPO / "packs/schema/manifest.schema.json").read_text())
PHONE_ROLES = {"tiles", "routing", "traffic", "admins", "search", "data", "style", "license"}


@pytest.fixture(scope="module")
def manifest(fixture_pack):
    return json.loads((fixture_pack / "manifest.json").read_text())


def _sha(b):
    return hashlib.sha256(b).hexdigest()


def test_manifest_valid_against_schema(manifest):
    jsonschema.validate(manifest, SCHEMA)
    assert manifest["format"] == 1 and manifest["id"] == "fixture" and manifest["version"] == "2026-12-14"
    assert manifest["valhalla_version"].startswith("3.9.")
    assert manifest["coverage"]["type"] == "MultiPolygon" and manifest["routing_area"] == manifest["coverage"]
    assert manifest["osm_timestamp"] == "2026-12-13T20:00:00Z"
    assert manifest["features"] == {"camera_alerts": True}
    assert {f["role"] for f in manifest["files"]} == PHONE_ROLES | {"hub"}
    assert manifest["probe"]["segments"] and all(len(k) == 16 for k in manifest["probe"]["segments"])


def test_every_hash_and_size_matches(manifest, fixture_pack):
    for f in manifest["files"]:
        raw = (fixture_pack / f["url"]).read_bytes()
        assert len(raw) == f["bytes"] and _sha(raw) == f["sha256"], f["url"]
        assert f["compression"] in ("none", "gzip")
        if f["compression"] == "gzip":
            body = gzip.decompress(raw)
            assert len(body) == f["unpacked_bytes"] and _sha(body) == f["unpacked_sha256"], f["url"]
        assert f["url"].startswith("fixture-")
    names = {f["role"]: f["url"] for f in manifest["files"]}
    assert names["routing"] == "fixture-valhalla-tiles.tar.gz"
    assert names["tiles"] == "fixture-tiles.pmtiles" and names["license"] == "fixture-LICENSE-DATA.txt"
    assert sorted(p.name for p in fixture_pack.iterdir()) == sorted([*names.values(), "manifest.json"])


def test_assets_under_2gib(manifest, fixture_pack):
    for p in fixture_pack.iterdir():
        assert p.stat().st_size < 2 * 1024**3


def test_hub_file_not_for_phone(manifest):
    hub = [f for f in manifest["files"] if f["role"] == "hub"]
    assert len(hub) == 1 and hub[0]["phone"] is False and hub[0]["name"] == "segments.csv"
    assert all(f.get("phone", True) for f in manifest["files"] if f["role"] != "hub")


def test_databases_open(manifest, fixture_pack, tmp_path):
    import sqlite3

    for role in ("search", "data"):
        f = next(f for f in manifest["files"] if f["role"] == role)
        db = tmp_path / f["name"]
        db.write_bytes(gzip.decompress((fixture_pack / f["url"]).read_bytes()))
        con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
        assert con.execute("PRAGMA journal_mode").fetchone()[0] == "delete"
        assert dict(con.execute("SELECT k, v FROM meta"))["version"] == "2026-12-14"
        if role == "search":
            hits = con.execute("SELECT e.name FROM entries_fts JOIN entries e ON e.id = entries_fts.rowid "
                               "WHERE entries_fts MATCH '\"piedm\"*'").fetchall()
            assert hits == [("Piedmont Hospital",)]
        else:
            keys = {k for (k,) in con.execute("SELECT key FROM segments")}
            assert set(manifest["probe"]["segments"]) <= keys
            assert con.execute("SELECT count(*) FROM places").fetchone()[0] > 0
        con.close()


def test_runtime_key_signature_verifies(manifest, fixture_pack, tmp_path):
    key = Ed25519PrivateKey.generate()  # made here, never written
    pub = base64.b64encode(key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)).decode()
    pub_json = tmp_path / "pub.json"
    pub_json.write_text(json.dumps({"key_id": "pn-test", "public_key": pub}))
    signed = tmp_path / "manifest.json"
    shutil.copyfile(fixture_pack / "manifest.json", signed)
    body = signed.read_bytes()
    (tmp_path / "manifest.json.sig").write_text(
        json.dumps({"alg": "ed25519", "key_id": "pn-test", "sig": base64.b64encode(key.sign(body)).decode()}))
    assert sign.verify_file(pub_json, signed)
    tool = REPO / "tools/pack-key.sh"
    if tool.exists() and shutil.which("openssl"):
        assert subprocess.run([str(tool), "verify", str(pub_json), str(signed)]).returncode == 0
    signed.write_bytes(body.replace(b'"fixture"', b'"fixturf"', 1))
    assert not sign.verify_file(pub_json, signed)
    if tool.exists() and shutil.which("openssl"):
        assert subprocess.run([str(tool), "verify", str(pub_json), str(signed)], capture_output=True).returncode == 1


def test_catalog_update_replaces_entry(manifest):
    old = {"format": 1, "updated": "2026-01-01T00:00:00Z", "packs": [
        {"id": "fixture", "name": "Fixture", "version": "2026-01-01", "manifest": "../old/manifest.json",
         "download_bytes": 1, "disk_bytes": 1, "bbox": [0, 0, 1, 1]},
        {"id": "alabama", "name": "Alabama", "version": "2026-01-01", "manifest": "../a/manifest.json",
         "download_bytes": 1, "disk_bytes": 1, "bbox": [0, 0, 1, 1]}]}
    new = update_catalog(old, manifest, "../pack-fixture-2026-12-14/manifest.json", "2026-12-14T05:00:00Z")
    jsonschema.validate(new, SCHEMA)
    assert [p["id"] for p in new["packs"]] == ["alabama", "fixture"]
    entry = new["packs"][1]
    assert entry["version"] == "2026-12-14" and entry["manifest"] == "../pack-fixture-2026-12-14/manifest.json"
    download, disk = sizes(manifest)
    assert entry["download_bytes"] == download == sum(f["bytes"] for f in manifest["files"] if f.get("phone", True))
    assert entry["disk_bytes"] == disk > download
    w, s, e, n = entry["bbox"]
    assert -84.42 < w < e < -84.35 and 33.72 < s < n < 33.79
    assert update_catalog(None, manifest, "m.json", "2026-12-14T05:00:00Z")["packs"] == [{**entry, "manifest": "m.json"}]
    with pytest.raises(ValueError):
        update_catalog({"format": 2, "packs": []}, manifest, "m.json", "2026-12-14T05:00:00Z")


def test_catalog_update_cli(manifest, fixture_pack, tmp_path):
    import sys

    out = tmp_path / "catalog.json"
    subprocess.run([sys.executable, "-m", "privatenav_setup.pack", "catalog-update", "--manifest",
                    str(fixture_pack / "manifest.json"), "--manifest-ref", "../pack-fixture-2026-12-14/manifest.json",
                    "--updated", "2026-12-14T05:00:00Z", "--out", str(out)], check=True)
    jsonschema.validate(json.loads(out.read_text()), SCHEMA)


def test_reproducible(manifest, tmp_path):
    """Same inputs and --version: search, data, style, license and the hub list are byte-identical. The Valhalla
    tiles, traffic file and admin areas are not compared: Valhalla stamps build times into them."""
    again = json.loads(build_fixture_pack(tmp_path / "dist", tmp_path / "work").read_text())
    a = {f["role"]: f for f in manifest["files"]}
    b = {f["role"]: f for f in again["files"]}
    for role in ("search", "data", "style", "license", "hub", "tiles"):
        assert a[role]["sha256"] == b[role]["sha256"], role
    assert manifest["probe"] == again["probe"]


def test_license_file_present(manifest, fixture_pack):
    f = next(f for f in manifest["files"] if f["role"] == "license")
    text = (fixture_pack / f["url"]).read_text()
    assert "© OpenStreetMap contributors" in text and "Open Database License" in text
    assert "2026-12-13T20:00:00Z" in text
    assert "Built from OpenStreetMap data with the Private Nav pipeline, commit 0123456789abcdef0123456789abcdef01234567: https://github.com/MidnixhtW/GPS" in text


def _catalog_with(version: str, updated: str = "2026-01-01T00:00:00Z") -> dict:
    return {"format": 1, "updated": updated, "packs": [
        {"id": "fixture", "name": "Fixture", "version": version, "manifest": "../old/manifest.json",
         "download_bytes": 1, "disk_bytes": 1, "bbox": [0, 0, 1, 1]}]}


def test_catalog_refuses_older_pack(manifest):
    """Review M7: the app's anti-rollback would refuse a catalog that steps a pack back; refuse it here first."""
    with pytest.raises(ValueError, match="older"):
        update_catalog(_catalog_with("2027-01-01"), manifest, "m.json", "2027-02-01T00:00:00Z")
    with pytest.raises(ValueError, match="older"):
        update_catalog(_catalog_with("2026-12-14-2"), manifest, "m.json", "2027-02-01T00:00:00Z")
    forced = update_catalog(_catalog_with("2027-01-01"), manifest, "m.json", "2027-02-01T00:00:00Z", force=True)
    assert forced["packs"][0]["version"] == "2026-12-14"
    # A same-day rebuild (-2) is newer than the plain date.
    assert update_catalog(_catalog_with("2026-12-13"), manifest, "m.json", "2027-02-01T00:00:00Z")


def test_catalog_refuses_updated_not_later(manifest):
    with pytest.raises(ValueError, match="updated"):
        update_catalog(_catalog_with("2026-01-01", "2027-02-01T00:00:00Z"), manifest, "m.json", "2027-02-01T00:00:00Z")
    assert update_catalog(_catalog_with("2026-01-01", "2027-02-01T00:00:00Z"), manifest, "m.json",
                          "2027-02-01T00:00:00Z", force=True)


def test_catalog_bbox_never_shrinks(manifest):
    w, s, e, n = update_catalog(None, manifest, "m.json", "2026-12-14T05:00:00Z")["packs"][0]["bbox"]
    from privatenav_setup.pack.catalog import _bbox

    tw, ts, te, tn = _bbox(manifest["coverage"])
    assert w <= tw and s <= ts and e >= te and n >= tn
    assert all(abs(a - b) < 0.0001 for a, b in zip((w, s, e, n), (tw, ts, te, tn)))
    assert all(round(v, 4) == v for v in (w, s, e, n))
    # Values that rounding to nearest would move inward.
    m = {**manifest, "coverage": {"type": "Polygon", "coordinates": [[[-84.41234, 33.73114], [-84.35116, 33.73114],
                                                                      [-84.35116, 33.78886], [-84.41234, 33.73114]]]}}
    assert update_catalog(None, m, "m.json", "2026-12-14T05:00:00Z")["packs"][0]["bbox"] == [-84.4124, 33.7311, -84.3511, 33.7889]


def test_manifest_valhalla_version_is_the_builder(manifest):
    """Review M6: the label the app's 3.9.x check trusts is the engine that built the tiles, not a constant."""
    import valhalla

    assert manifest["valhalla_version"] == valhalla.__version__
