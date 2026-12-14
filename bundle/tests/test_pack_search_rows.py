"""Search rows from OSM (plan Task 28, spec §7.6)."""

import pytest

from conftest import FIX
from privatenav_setup.pack.search_index import CATEGORIES, Row, assign_cities, collect_rows

SEARCH_OSM = FIX / "search.osm"


@pytest.fixture(scope="module")
def rows():
    rows = collect_rows(SEARCH_OSM)
    assign_cities(rows, SEARCH_OSM)
    return rows


def one(rows, name, kind=None):
    found = [r for r in rows if r.name == name and (kind is None or r.kind == kind)]
    assert len(found) == 1, (name, found)
    return found[0]


def test_places_have_weight_by_type_and_population(rows):
    city, town, hamlet = one(rows, "Fixtureville", "place"), one(rows, "Gridtown"), one(rows, "Little Hamlet")
    hood = one(rows, "North End")
    assert (city.category, town.category, hamlet.category, hood.category) == ("City", "Town", "Hamlet", "Neighborhood")
    assert 1.0 >= city.weight > town.weight > hamlet.weight > 0
    assert hood.weight > 0
    assert all(r.weight == 0 for r in rows if r.kind != "place")


def test_poi_category(rows):
    assert one(rows, "Piedmont Hospital").category == "Hospital"
    assert one(rows, "Grid Diner").category == "Restaurant"
    assert one(rows, "Corner Shop").category == "Convenience Store"
    assert one(rows, "Grid Hotel").category == "Hotel"
    assert one(rows, "Grid Clinic").category == "Clinic"
    assert one(rows, "Fixture Field").category == "Airport"
    assert one(rows, "Grid Station").category == "Station"
    assert one(rows, "Old Mill").category == "Mill"  # not in the table: title-cased value
    assert one(rows, "Grid Law Office").category == "Lawyer"
    assert one(rows, "Mystery Store").category == "Shop"  # shop=yes: the key
    assert ("amenity", "restaurant") in CATEGORIES
    park = one(rows, "Grid Park")
    assert park.kind == "poi" and park.category == "Park"
    assert park.lat == pytest.approx(33.7580, abs=1e-4) and park.lon == pytest.approx(-84.3810, abs=1e-4)
    assert all(isinstance(r, Row) for r in rows)


def test_poi_keeps_its_address(rows):
    store = one(rows, "Mystery Store", "poi")
    assert (store.housenumber, store.street) == ("7", "Mid St")
    addr = one(rows, "7 Mid St", "address")  # it is an address too
    assert (addr.housenumber, addr.street) == ("7", "Mid St")


def test_address_rows(rows):
    a = one(rows, "123 South Ave")
    assert (a.kind, a.housenumber, a.street, a.category) == ("address", "123", "South Ave", None)
    assert (a.lat, a.lon) == (33.7501, -84.3875)


def test_building_address_at_centroid(rows):
    b = one(rows, "200 Mid St")
    assert (b.kind, b.housenumber, b.street) == ("address", "200", "Mid St")
    assert b.lat == pytest.approx(33.7554, abs=1e-5) and b.lon == pytest.approx(-84.3870, abs=1e-5)
    tower = one(rows, "Grid Tower")  # a named building is named by its name, with its address beside it
    assert (tower.kind, tower.housenumber, tower.street) == ("address", "300", "Mid St")


def test_street_one_row_per_name_and_city(rows):
    peach = sorted((r for r in rows if r.name == "Peachtree St NE"), key=lambda r: r.lat)
    assert [(r.kind, r.city) for r in peach] == [("street", "Gridtown"), ("street", "Fixtureville")]
    long_piece = peach[1]  # way 611 (1.3 km) is longer than way 610 (0.2 km): its middle
    assert long_piece.lat == pytest.approx(33.7560, abs=1e-4) and long_piece.lon == pytest.approx(-84.3780, abs=1e-4)
    assert long_piece.street == "Peachtree St NE"


def test_road_refs(rows):
    i75 = one(rows, "I-75")  # a motorway with only a ref is named by it
    assert (i75.kind, i75.ref) == ("street", "I 75")
    ponce = one(rows, "Ponce Ave")
    assert ponce.ref == "GA 78"


def test_unnamed_ignored(rows):
    names = {r.name for r in rows}
    assert None not in names and "" not in names
    assert "Grid Trail" not in names  # a footway is not a street
    assert len([r for r in rows if r.kind == "street"]) == 4  # Peachtree x2, I-75, Ponce Ave; way 613 has no name


def test_city_from_tag(rows):
    assert one(rows, "Grid Diner").city == "Peachville"


def test_city_from_boundary(rows):
    # Corner Shop is nearer Gridtown's node than Fixtureville's, but inside Fixtureville's boundary.
    assert one(rows, "Corner Shop").city == "Fixtureville"
    assert one(rows, "Piedmont Hospital").city == "Fixtureville"
    assert one(rows, "Fixtureville", "place").city == "Fixtureville"


def test_city_fallback_nearest_place(rows):
    assert one(rows, "Gridtown Café").city == "Gridtown"
    assert one(rows, "Gridtown").city == "Gridtown"


def test_city_none_beyond_15km(rows):
    assert one(rows, "Faraway Bait Shop").city is None
