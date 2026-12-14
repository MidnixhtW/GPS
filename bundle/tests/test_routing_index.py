import collections
import gzip
import json
import subprocess

import pytest

from conftest import HUB
from privatenav_setup.routing import build_routing, valhalla_config
from privatenav_setup.segment_index import (
    build_segments,
    polyline6,
    tile12,
    write_csv,
    write_tiles,
)


@pytest.fixture(scope="module")
def built(tmp_path_factory, sample_pbf):
    data = tmp_path_factory.mktemp("data")
    cfg = build_routing(sample_pbf, data)
    return data, cfg


def test_config_paths(tmp_path):
    c = valhalla_config(tmp_path)
    assert c["mjolnir"]["tile_extract"] == str(tmp_path / "valhalla/tiles.tar")
    assert c["mjolnir"]["traffic_extract"] == str(tmp_path / "valhalla/traffic.tar")
    assert c["logging"] == {"type": "", "color": False}
    assert c["httpd"]["service"]["listen"] == "tcp://*:8002"
    c = valhalla_config(tmp_path, container=True)
    assert c["mjolnir"]["traffic_extract"] == "/data/valhalla/traffic.tar"
    assert c["mjolnir"]["admin"] == "/data/valhalla/admins.sqlite"


def test_traffic_skeleton_exists(built):
    data, cfg = built
    assert (data / "valhalla/traffic.tar").stat().st_size > 0
    assert (data / "valhalla/tiles.tar").stat().st_size > 0
    assert not (data / "valhalla/tiles").exists()
    assert cfg == data / "valhalla/valhalla.json"


def test_segment_identity(built):
    _, cfg = built
    segs = build_segments(cfg)
    by_way = collections.Counter(s.way_id for s in segs)
    assert by_way[100] == 4 and by_way[102] == 2  # two-way: 2 sections x 2 directions; oneway: 2
    assert sorted(s.index for s in segs if s.way_id == 100) == [0, 1, 2, 3]
    assert {s.road_class for s in segs if s.way_id == 102} == {"motorway"}
    assert {s.road_class for s in segs if s.way_id == 101} == {"residential"}
    assert all(s.edge_id for s in segs) and len({(s.way_id, s.index) for s in segs}) == len(segs)
    # index follows GraphId order within a way
    w100 = sorted((s for s in segs if s.way_id == 100), key=lambda s: s.index)
    assert [s.edge_id for s in w100] == sorted(s.edge_id for s in w100)
    # the motorway runs west to east only
    for s in segs:
        if s.way_id == 102:
            assert s.shape[0][0] < s.shape[-1][0]
    assert {(s.tile_x, s.tile_y) for s in segs} == {tile12(33.755, -84.385)}


def test_deterministic(built):
    _, cfg = built
    assert build_segments(cfg) == build_segments(cfg)


def test_polyline6():
    from valhalla.midgard.utils import decode_polyline

    pts = [(-120.2, 38.5), (-120.95, 40.7), (-126.453, 43.252)]
    # Google's documented example (precision 1e5)
    assert polyline6(pts, precision=5) == "_p~iF~ps|U_ulLnnqC_mqNvxq`@"
    back = decode_polyline(polyline6(pts), precision=6, order="lnglat")
    assert [tuple(round(v, 6) for v in p) for p in back] == pts


def test_csv_and_tiles(built, tmp_path):
    _, cfg = built
    segs = build_segments(cfg)
    write_csv(segs, tmp_path / "s.csv", "sample-1")
    text = (tmp_path / "s.csv").read_text()
    assert text.startswith("# version=sample-1\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n")
    assert len(text.splitlines()) == 2 + len(segs)
    n = write_tiles(segs, tmp_path / "www", "sample-1")
    assert n >= 1
    first = next((tmp_path / "www/segments/sample-1/12").rglob("*.json"))
    tile = json.loads(first.read_text())
    assert tile["version"] == "sample-1" and {"w", "i", "c", "g"} <= tile["segments"][0].keys()
    assert json.loads(gzip.decompress(first.with_suffix(".json.gz").read_bytes())) == tile
    assert len(list((tmp_path / "www/segments/sample-1/12").rglob("*.json"))) == n


def test_hub_reads_csv(built, tmp_path):
    data, cfg = built
    write_csv(build_segments(cfg), tmp_path / "s.csv", "sample-1")
    r = subprocess.run(
        ["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "check_segments", "--",
         str(tmp_path / "s.csv"), str(data / "valhalla/traffic.tar")],
        capture_output=True, text=True, check=True,
    )
    assert r.stdout.startswith("ok ")


def test_cli_routing_stage(tmp_path, sample_pbf):
    from conftest import FIX
    from privatenav_setup.__main__ import main

    data = tmp_path / "data"
    data.mkdir()
    (data / "extract.osm.pbf").write_bytes(sample_pbf.read_bytes())
    assert main(["routing", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) == 0
    bi = json.loads((data / "build.json").read_text())
    assert (data / "segments.csv").read_text().startswith(f"# version={bi['version']}\n")
    assert list((data / "www/segments" / bi["version"] / "12").rglob("*.json.gz"))
    assert (data / "valhalla/traffic.tar").exists()


def test_cli_routing_stage_writes_place_tiles(tmp_path):
    """The routing stage also writes place tiles; cameras stay out unless the config allows them."""
    import osmium
    from conftest import FIX
    from privatenav_setup.__main__ import main

    data = tmp_path / "data"
    data.mkdir()
    import xml.etree.ElementTree as ET

    roots = [ET.parse(FIX / f).getroot() for f in ("sample.osm", "places.osm")]
    order = {"node": 0, "way": 1, "relation": 2}
    merged = ET.Element("osm", version="0.6")
    merged.extend(sorted((e for r in roots for e in r), key=lambda e: (order[e.tag], int(e.get("id")))))
    osm = tmp_path / "merged.osm"
    ET.ElementTree(merged).write(osm, encoding="utf-8", xml_declaration=True)
    with osmium.SimpleWriter(str(data / "extract.osm.pbf")) as w:
        for o in osmium.FileProcessor(str(osm)):
            w.add(o)
    assert main(["routing", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) == 0
    version = json.loads((data / "build.json").read_text())["version"]
    files = list((data / "www/places" / version / "12").rglob("*.json"))
    kinds = {p["k"] for f in files for p in json.loads(f.read_text())["places"]}
    assert kinds == {"fuel", "charging", "parking"}
    assert all(f.with_suffix(".json.gz").exists() for f in files)
    assert json.loads((data / "build.json").read_text())["cameras"] is False
