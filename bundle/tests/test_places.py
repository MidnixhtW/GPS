"""Place tiles: fuel, charging, parking and (when the host allows it) cameras,
written per zoom-12 tile next to the segment tiles."""

import gzip
import json

import osmium
import pytest

from conftest import FIX
from privatenav_setup.places import Place, _direction_deg, extract_places, write_place_tiles
from privatenav_setup.segment_index import tile12


@pytest.fixture(scope="module")
def places_pbf(tmp_path_factory):
    pbf = tmp_path_factory.mktemp("places") / "places.osm.pbf"
    with osmium.SimpleWriter(str(pbf)) as w:
        for obj in osmium.FileProcessor(str(FIX / "places.osm")):
            w.add(obj)
    return pbf


def by_kind(places, kind):
    return [p for p in places if p.k == kind]


def test_extracts_fuel_charging_parking(places_pbf):
    places = extract_places(places_pbf, cameras=False)
    (fuel,) = by_kind(places, "fuel")
    assert fuel.n == "Peach Fuel"
    assert (fuel.lat, fuel.lon) == (33.75123, -84.38988)
    (charging,) = by_kind(places, "charging")
    assert charging.n == "Mid St Chargers"
    (lot,) = by_kind(places, "parking")
    assert lot.n == "Grid Lot"
    assert (lot.lat, lot.lon) == (33.7575, -84.3865)


def test_private_parking_dropped(places_pbf):
    lots = by_kind(extract_places(places_pbf, cameras=False), "parking")
    assert [p.n for p in lots] == ["Grid Lot"]


def test_cameras_only_when_enabled(places_pbf):
    off = extract_places(places_pbf, cameras=False)
    assert not by_kind(off, "speed_camera") and not by_kind(off, "red_light_camera")
    on = extract_places(places_pbf, cameras=True)
    speed = sorted(by_kind(on, "speed_camera"), key=lambda p: p.lon)
    assert [p.m for p in speed] == [50, 56]  # 35 mph -> 56 km/h
    (red,) = by_kind(on, "red_light_camera")
    assert (red.lat, red.lon) == (33.755, -84.3852)


def test_camera_direction_from_direction_or_camera_direction(places_pbf):
    on = extract_places(places_pbf, cameras=True)
    speed = sorted(by_kind(on, "speed_camera"), key=lambda p: p.lon)
    assert [p.d for p in speed] == [90, 45]  # direction=90, camera:direction=NE
    (red,) = by_kind(on, "red_light_camera")
    assert red.d is None


@pytest.mark.parametrize(
    "value,expected",
    [("90", 90), ("360", 0), ("-90", 270), ("12.6", 13), ("N", 0), ("SSW", 202), ("forward", None), ("backward", None), ("both", None), ("45-90", None), ("", None), ("10;190", None)],
)
def test_direction_degrees(value, expected):
    assert _direction_deg(value) == expected


def test_camera_direction_written_to_tile(tmp_path):
    write_place_tiles([Place("speed_camera", 33.75, -84.39, None, 50, [], 90)], tmp_path, "v9")
    x, y = tile12(33.75, -84.39)
    body = json.loads((tmp_path / "places" / "v9" / "12" / str(x) / f"{y}.json").read_text())
    assert body["places"] == [{"k": "speed_camera", "lat": 33.75, "lon": -84.39, "m": 50, "d": 90}]


def test_charging_sockets(places_pbf):
    (charging,) = by_kind(extract_places(places_pbf, cameras=False), "charging")
    assert charging.s == ["ccs", "type2"]


def test_place_tiles_written_and_gzipped(tmp_path):
    places = [
        Place("fuel", 33.75, -84.39, "A", None, []),
        Place("charging", 33.75, -84.39, None, None, ["ccs"]),
        Place("speed_camera", 40.0, -100.0, None, 50, []),
    ]
    assert write_place_tiles(places, tmp_path, "v9") == 2
    x, y = tile12(33.75, -84.39)
    f = tmp_path / "places" / "v9" / "12" / str(x) / f"{y}.json"
    body = json.loads(f.read_text())
    assert body == {
        "version": "v9",
        "places": [
            {"k": "fuel", "lat": 33.75, "lon": -84.39, "n": "A"},
            {"k": "charging", "lat": 33.75, "lon": -84.39, "s": ["ccs"]},
        ],
    }
    assert gzip.decompress((f.parent / f"{y}.json.gz").read_bytes()) == f.read_bytes()
