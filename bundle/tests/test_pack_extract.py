"""Buffered pack area, Geofabrik downloads, merge and cut (plan Task 25, spec §6.3)."""

import hashlib
import math
import shutil

import osmium
import pytest
from shapely.geometry import Point, shape

from conftest import FIX
from privatenav_setup.pack import extract
from privatenav_setup.pack.definitions import PackDef, load
from privatenav_setup.poly import parse_poly

KM_PER_DEG_LAT = 6371.0088 * math.pi / 180


def _square_poly(lat, lon, half_deg):
    pts = [(lon - half_deg, lat - half_deg), (lon + half_deg, lat - half_deg), (lon + half_deg, lat + half_deg),
           (lon - half_deg, lat + half_deg), (lon - half_deg, lat - half_deg)]
    return "sq\n1\n" + "".join(f"  {x:.6E}  {y:.6E}\n" for x, y in pts) + "END\nEND\n"


def test_buffer_grows_area():
    text = (FIX / "sample.poly").read_text()
    area = extract.buffered_area(text, 25)
    assert area["type"] == "MultiPolygon"
    grown = shape(area)
    original = shape({"type": "Polygon", "coordinates": [parse_poly(text)[0]]})
    assert grown.area > original.area
    for x, y in parse_poly(text)[0]:
        assert grown.contains(Point(x, y))
    # coordinates are rounded as coverage_geojson rounds them
    for poly in area["coordinates"]:
        for ring in poly:
            assert ring[0] == ring[-1]
            assert all(round(v, 4) == v for p in ring for v in p)


def test_buffer_km_is_km_not_degrees():
    lat, lon, half = 33.0, -84.0, 0.1
    area = shape(extract.buffered_area(_square_poly(lat, lon, half), 1.0))
    minx, miny, maxx, maxy = area.bounds
    grow_y_km = ((maxy - miny) - 2 * half) / 2 * KM_PER_DEG_LAT
    grow_x_km = ((maxx - minx) - 2 * half) / 2 * KM_PER_DEG_LAT * math.cos(math.radians(lat))
    assert grow_y_km == pytest.approx(1.0, rel=0.05)
    assert grow_x_km == pytest.approx(1.0, rel=0.05)


def test_buffer_merges_states():
    a = _square_poly(33.0, -84.0, 0.1).split("\n")[1:-2]  # "1", points, "END"
    b = _square_poly(33.0, -83.0, 0.1).split("\n")[1:-2]  # ~70 km away
    text = "\n".join(["two", *a, "2", *b[1:], "END"]) + "\n"
    assert len(parse_poly(text)) == 2
    assert len(extract.buffered_area(text, 5)["coordinates"]) == 2
    assert len(extract.buffered_area(text, 40)["coordinates"]) == 1  # the buffers overlap: one area


def test_poly_round_trip(tmp_path):
    area = extract.buffered_area((FIX / "sample.poly").read_text(), 2)
    path = tmp_path / "area.poly"
    extract.write_poly(area, path)
    rings = parse_poly(path.read_text())
    assert [[list(p) for p in r] for r in rings] == [poly[0] for poly in area["coordinates"]]


def test_poly_round_trip_multipolygon_with_hole(tmp_path):
    area = {"type": "MultiPolygon", "coordinates": [
        [[[0, 0], [4, 0], [4, 4], [0, 4], [0, 0]], [[1, 1], [2, 1], [2, 2], [1, 1]]],
        [[[10, 10], [11, 10], [11, 11], [10, 10]]],
    ]}
    path = tmp_path / "a.poly"
    extract.write_poly(area, path)
    text = path.read_text()
    assert text.count("END") == 4 and "\n!" in text
    assert [[list(p) for p in r] for r in parse_poly(text)] == [area["coordinates"][0][0], area["coordinates"][1][0]]


@pytest.mark.skipif(shutil.which("osmium") is None, reason="osmium-tool is not installed (runs in CI)")
def test_merge_and_cut_fixture(tmp_path, sample_pbf):
    area = extract.buffered_area((FIX / "sample.poly").read_text(), 1)
    poly = tmp_path / "area.poly"
    extract.write_poly(area, poly)
    far = tmp_path / "far.osm"  # one node well outside the area: the cut drops it
    far.write_text('<?xml version="1.0"?>\n<osm version="0.6"><node id="9999" version="1" lat="34.5" lon="-83.0"/></osm>\n')
    out = extract.merge_and_cut([sample_pbf, FIX / "places.osm", far], poly, tmp_path / "cut.osm.pbf")
    ways = {w.id for w in osmium.FileProcessor(str(out), osmium.osm.WAY)}
    nodes = {n.id for n in osmium.FileProcessor(str(out), osmium.osm.NODE)}
    assert {100, 101, 102} <= ways
    assert 201 in nodes and 9999 not in nodes
    # the source timestamp is kept in the cut's header (build_info reads it)
    assert extract.osm_timestamp([out]) == "2026-12-13T21:00:00Z"


def test_osm_timestamp_falls_back_to_newest_object():
    assert extract.osm_timestamp([FIX / "sample.osm"]) == "2026-12-13T20:00:00Z"


def test_download_urls(tmp_path, monkeypatch):
    calls = []
    body = b"pbf bytes"

    def fake_fetch(url, dest):
        calls.append(url)
        if url.endswith(".md5"):
            dest.write_text(hashlib.md5(body).hexdigest() + "  file\n")
        elif url.endswith(".poly"):
            dest.write_text((FIX / "sample.poly").read_text())
        else:
            dest.write_bytes(body)

    monkeypatch.setattr(extract, "_fetch", fake_fetch)
    pdef = PackDef(id="t", name="T", states=["georgia"], neighbors=["alabama", "florida"])
    pbfs = extract.download_sources(pdef, tmp_path)
    base = "https://download.geofabrik.de/north-america/us"
    assert calls == [
        f"{base}/georgia-latest.osm.pbf.md5", f"{base}/georgia-latest.osm.pbf",
        f"{base}/alabama-latest.osm.pbf.md5", f"{base}/alabama-latest.osm.pbf",
        f"{base}/florida-latest.osm.pbf.md5", f"{base}/florida-latest.osm.pbf",
        f"{base}/georgia.poly",
    ]
    assert [p.name for p in pbfs] == ["georgia-latest.osm.pbf", "alabama-latest.osm.pbf", "florida-latest.osm.pbf"]
    assert (tmp_path / "area-source.poly").read_text() == (FIX / "sample.poly").read_text()


def test_download_md5_mismatch(tmp_path, monkeypatch):
    def fake_fetch(url, dest):
        dest.write_text("0" * 32 + "\n") if url.endswith(".md5") else dest.write_bytes(b"x")

    monkeypatch.setattr(extract, "_fetch", fake_fetch)
    with pytest.raises(extract.ExtractError, match="MD5"):
        extract.download_sources(PackDef(id="t", name="T", states=["georgia"], neighbors=[]), tmp_path)
    assert not (tmp_path / "georgia-latest.osm.pbf").exists()


def test_download_skipped_for_local_extract(tmp_path, monkeypatch):
    monkeypatch.setattr(extract, "_fetch", lambda *a: pytest.fail("no download for a local extract"))
    pdef = load(str(FIX / "pack-fixture.toml"))
    assert extract.download_sources(pdef, tmp_path) == [pdef.extract, *pdef.extra_extracts]
