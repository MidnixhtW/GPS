"""Stable segment keys (plan Task 26, spec §6.4, §7.2)."""

import hashlib
import json

import pytest

from conftest import REPO
from privatenav_setup.routing import build_routing
from privatenav_setup.segment_index import (Segment, assign_keys, build_segments, polyline6, segment_key, write_csv,
                                            write_tiles)

VECTORS = json.loads((REPO / "packs/schema/segment-key-vectors.json").read_text())


@pytest.fixture(scope="module")
def segments(tmp_path_factory, sample_pbf):
    return build_segments(build_routing(sample_pbf, tmp_path_factory.mktemp("keys")))


def test_vectors():
    assert len(VECTORS) >= 7
    for v in VECTORS:
        assert segment_key(v["way_id"], [tuple(p) for p in v["shape"]]) == v["key"], v["note"]


def test_keys_unique_on_fixture(segments):
    keys = [s.key for s in segments]
    assert all(len(k) == 16 and int(k, 16) >= 0 for k in keys)
    assert len(set(keys)) == len(keys)
    for s in segments:
        assert s.key == segment_key(s.way_id, s.shape)  # no duplicates on the grid: every key is the plain one


def test_duplicates_get_suffix_by_edge_id():
    shape = [(-84.39, 33.75), (-84.389, 33.751), (-84.39, 33.75)]
    a = Segment(9, 1, 20, "primary", 0, 0, shape)
    b = Segment(9, 0, 10, "primary", 0, 0, list(shape))
    c = Segment(9, 2, 30, "primary", 0, 0, list(shape))
    assign_keys([a, b, c])
    base = segment_key(9, shape)
    text = "pn-seg-v1|9|33.750000,-84.390000|33.751000,-84.389000|33.750000,-84.390000"
    assert hashlib.sha256(text.encode()).hexdigest()[:16] == base
    assert b.key == base  # lowest edge id keeps the plain key
    assert a.key == hashlib.sha256((text + "|1").encode()).hexdigest()[:16]
    assert c.key == hashlib.sha256((text + "|2").encode()).hexdigest()[:16]


def test_csv_has_key_column(segments, tmp_path):
    write_csv(segments, tmp_path / "s.csv", "v1")
    lines = (tmp_path / "s.csv").read_text().splitlines()
    assert lines[1] == "way_id,index,edge_id,road_class,tile_x,tile_y,key"
    rows = [l.split(",") for l in lines[2:]]
    assert [r[6] for r in rows] == [s.key for s in segments]


def test_tile_items_have_k(segments, tmp_path):
    write_tiles(segments, tmp_path / "www", "v1")
    items = [i for f in (tmp_path / "www").rglob("*.json") for i in json.loads(f.read_text())["segments"]]
    assert items and all(len(i["k"]) == 16 for i in items)
    assert {i["k"] for i in items} == {s.key for s in segments}


def test_keys_stable_across_rebuild(tmp_path, sample_pbf):
    a = build_segments(build_routing(sample_pbf, tmp_path / "a"))
    b = build_segments(build_routing(sample_pbf, tmp_path / "b"))
    assert {s.key for s in a} == {s.key for s in b}


def _decode_polyline6(s: str) -> list[tuple[float, float]]:
    """As the app (Polyline6.kt) and the hub decode: integers / 1e6, returned as (lon, lat)."""
    out, i, lat, lon = [], 0, 0, 0
    while i < len(s):
        vals = []
        for _ in range(2):
            shift = result = 0
            while True:
                b = ord(s[i]) - 63
                i += 1
                result |= (b & 0x1F) << shift
                shift += 5
                if b < 0x20:
                    break
            vals.append(~(result >> 1) if result & 1 else result >> 1)
        lat += vals[0]
        lon += vals[1]
        out.append((lon / 1e6, lat / 1e6))
    return out


def test_key_recomputes_from_stored_polyline(segments):
    """P4 review I1: a key must recompute from the shape data.sqlite stores (polyline6, decoded as n / 1e6)."""
    for s in segments:
        assert segment_key(s.way_id, _decode_polyline6(polyline6(s.shape))) == s.key


def test_key_same_for_valhalla_and_reader_doubles_at_ties():
    n = [(-84390005, 33750055), (-84389995, 33750065), (-84388885, 33751115)]
    valhalla = [(x * 1e-6, y * 1e-6) for x, y in n]
    reader = _decode_polyline6(polyline6(valhalla))
    assert reader == [(x / 1e6, y / 1e6) for x, y in n]
    assert valhalla != reader  # the doubles really differ
    assert segment_key(77, valhalla) == segment_key(77, reader)
