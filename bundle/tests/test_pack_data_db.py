"""data.sqlite: segments, segment tiles and places (plan Task 27, spec §7.2)."""

import json
import sqlite3

import pytest

from conftest import FIX, REPO
from privatenav_setup.pack import schema
from privatenav_setup.pack.data_db import write_data_db
from privatenav_setup.places import _item, extract_places
from privatenav_setup.routing import build_routing
from privatenav_setup.segment_index import build_segments, polyline6, tile12, write_tiles


@pytest.fixture(scope="module")
def segments(tmp_path_factory, sample_pbf):
    return build_segments(build_routing(sample_pbf, tmp_path_factory.mktemp("datadb")))


@pytest.fixture(scope="module")
def places():
    return extract_places(FIX / "places.osm", cameras=True)


@pytest.fixture(scope="module")
def db(tmp_path_factory, segments, places):
    path = tmp_path_factory.mktemp("db") / "data.sqlite"
    write_data_db(segments, places, path, "2026-12-14")
    con = sqlite3.connect(path)
    yield con
    con.close()


def test_segments_by_tile_match_segment_tiles(db, segments, tmp_path):
    write_tiles(segments, tmp_path / "www", "v")
    expected = {}
    for f in (tmp_path / "www/segments/v/12").rglob("*.json"):
        x, y = int(f.parent.name), int(f.stem)
        expected[(x, y)] = {i["k"] for i in json.loads(f.read_text())["segments"]}
    got = {}
    for x, y, k in db.execute("SELECT tile_x, tile_y, key FROM segment_tiles"):
        got.setdefault((x, y), set()).add(k)
    assert got == expected


def test_segment_rows(db, segments):
    rows = {r[0]: r for r in db.execute("SELECT key, way_id, idx, edge_id, road_class, tile_x, tile_y, shape FROM segments")}
    assert len(rows) == len(segments)
    for s in segments:
        assert rows[s.key] == (s.key, s.way_id, s.index, s.edge_id, s.road_class, s.tile_x, s.tile_y, polyline6(s.shape))


def test_places_round_trip(db, places):
    rows = db.execute("SELECT k, lat, lon, n, m, s, d, tile_x, tile_y FROM places ORDER BY id").fetchall()
    assert len(rows) == len(places) and len(places) >= 5
    for p, (k, lat, lon, n, m, s, d, tx, ty) in zip(places, rows):
        item = _item(p)
        assert (k, lat, lon) == (item["k"], item["lat"], item["lon"])
        assert n == item.get("n") and m == item.get("m")
        assert (s.split(",") if s else []) == item.get("s", [])
        assert (None if d is None else int(d)) == item.get("d")
        assert (tx, ty) == tile12(lat, lon)
    kinds = {r[0] for r in rows}
    assert {"fuel", "charging", "parking", "speed_camera", "red_light_camera"} <= kinds


def test_meta(db):
    assert dict(db.execute("SELECT k, v FROM meta")) == {"format": "1", "version": "2026-12-14"}


def test_rollback_journal_not_wal(db):
    # The phone opens pack databases read-only; a WAL database with no -shm file can't open that way (P3 review R6).
    assert db.execute("PRAGMA journal_mode").fetchone()[0] == "delete"
    assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"


def test_schema_is_shared_file(db):
    ref = sqlite3.connect(":memory:")
    ref.executescript((REPO / "packs/schema/data.sql").read_text())
    q = "SELECT type, name, sql FROM sqlite_master ORDER BY name"
    assert db.execute(q).fetchall() == ref.execute(q).fetchall()


def test_packaged_schema_is_a_copy():
    for name in ("data", "search"):
        assert schema.packaged(name) == (REPO / f"packs/schema/{name}.sql").read_text(), name
        assert schema.sql(name) == (REPO / f"packs/schema/{name}.sql").read_text()


def test_same_input_same_bytes(tmp_path, segments, places):
    write_data_db(segments, places, tmp_path / "a.sqlite", "v")
    write_data_db(segments, places, tmp_path / "b.sqlite", "v")
    assert (tmp_path / "a.sqlite").read_bytes() == (tmp_path / "b.sqlite").read_bytes()
