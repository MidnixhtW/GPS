"""search.sqlite for on-device search (plan Tasks 28-29, spec §7.6).

Rows: places (city, town, ... nodes, weighted by type and population), named POIs, addresses (nodes and building
centroids) and streets (one per name and city). Each row gets a city: its addr:city, else the smallest admin_level 8
boundary holding it, else the nearest place node within 15 km."""

from __future__ import annotations

import math
import re
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import osmium
import shapely

from ..segment_index import midpoint

EARTH_KM = 6371.0088
CITY_RADIUS_KM = 15.0


@dataclass
class Row:
    name: str
    housenumber: str | None
    street: str | None
    city: str | None
    kind: str  # place | poi | address | street
    category: str | None
    lat: float
    lon: float
    weight: float
    ref: str | None = None  # road number(s) of a street, as tagged ("I 75", "US 29;GA 8"); feeds alt
    length_m: float = 0.0  # length of a street piece (collect_rows); assign_cities keeps the longest


PLACE_TYPES = {  # place=* → (category, base weight); population adds up to 0.4
    "city": ("City", 0.6),
    "town": ("Town", 0.45),
    "village": ("Village", 0.3),
    "hamlet": ("Hamlet", 0.15),
    "suburb": ("Suburb", 0.3),
    "neighbourhood": ("Neighborhood", 0.2),
}
CITY_PLACES = {"city", "town", "village", "hamlet"}  # what a "nearest place" city may be

POI_KEYS = ("amenity", "shop", "healthcare", "tourism", "leisure", "office", "historic")
# Labels for common values; any other value is title-cased ("fast_food" → "Fast Food"), "yes" gives the key's label.
CATEGORIES: dict[tuple[str, str], str] = {
    ("amenity", "restaurant"): "Restaurant",
    ("amenity", "fast_food"): "Fast Food",
    ("amenity", "cafe"): "Cafe",
    ("amenity", "bar"): "Bar",
    ("amenity", "pub"): "Pub",
    ("amenity", "fuel"): "Gas Station",
    ("amenity", "charging_station"): "Charging Station",
    ("amenity", "parking"): "Parking",
    ("amenity", "hospital"): "Hospital",
    ("amenity", "clinic"): "Clinic",
    ("amenity", "doctors"): "Doctor",
    ("amenity", "dentist"): "Dentist",
    ("amenity", "pharmacy"): "Pharmacy",
    ("amenity", "school"): "School",
    ("amenity", "college"): "College",
    ("amenity", "university"): "University",
    ("amenity", "library"): "Library",
    ("amenity", "bank"): "Bank",
    ("amenity", "atm"): "ATM",
    ("amenity", "post_office"): "Post Office",
    ("amenity", "police"): "Police",
    ("amenity", "fire_station"): "Fire Station",
    ("amenity", "townhall"): "Town Hall",
    ("amenity", "courthouse"): "Courthouse",
    ("amenity", "place_of_worship"): "Place of Worship",
    ("amenity", "theatre"): "Theatre",
    ("amenity", "cinema"): "Cinema",
    ("amenity", "car_wash"): "Car Wash",
    ("amenity", "car_rental"): "Car Rental",
    ("amenity", "veterinary"): "Veterinarian",
    ("amenity", "bus_station"): "Bus Station",
    ("amenity", "ferry_terminal"): "Ferry Terminal",
    ("amenity", "toilets"): "Restrooms",
    ("shop", "supermarket"): "Supermarket",
    ("shop", "convenience"): "Convenience Store",
    ("shop", "car_repair"): "Car Repair",
    ("shop", "car"): "Car Dealer",
    ("shop", "hardware"): "Hardware Store",
    ("shop", "doityourself"): "Home Improvement",
    ("shop", "department_store"): "Department Store",
    ("shop", "clothes"): "Clothing Store",
    ("shop", "mall"): "Mall",
    ("shop", "alcohol"): "Liquor Store",
    ("shop", "bakery"): "Bakery",
    ("shop", "hairdresser"): "Hair Salon",
    ("shop", "tyres"): "Tire Shop",
    ("tourism", "hotel"): "Hotel",
    ("tourism", "motel"): "Motel",
    ("tourism", "museum"): "Museum",
    ("tourism", "attraction"): "Attraction",
    ("tourism", "camp_site"): "Campground",
    ("tourism", "viewpoint"): "Viewpoint",
    ("tourism", "information"): "Visitor Information",
    ("tourism", "zoo"): "Zoo",
    ("tourism", "aquarium"): "Aquarium",
    ("leisure", "park"): "Park",
    ("leisure", "golf_course"): "Golf Course",
    ("leisure", "stadium"): "Stadium",
    ("leisure", "sports_centre"): "Sports Center",
    ("leisure", "fitness_centre"): "Gym",
    ("leisure", "playground"): "Playground",
    ("leisure", "nature_reserve"): "Nature Reserve",
    ("leisure", "marina"): "Marina",
    ("healthcare", "hospital"): "Hospital",
    ("healthcare", "clinic"): "Clinic",
    ("healthcare", "pharmacy"): "Pharmacy",
    ("office", "government"): "Government Office",
    ("historic", "memorial"): "Memorial",
    ("historic", "monument"): "Monument",
    ("aeroway", "aerodrome"): "Airport",
    ("railway", "station"): "Station",
}
KEY_LABELS = {"amenity": "Amenity", "shop": "Shop", "healthcare": "Healthcare", "tourism": "Attraction",
              "leisure": "Leisure", "office": "Office", "historic": "Historic Site"}

STREET_HIGHWAYS = {
    "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "living_street",
    "service", "road", "pedestrian", "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
}
_POP = re.compile(r"^\s*([0-9][0-9,. ]*)")


def _category(key: str, value: str) -> str:
    if (key, value) in CATEGORIES:
        return CATEGORIES[(key, value)]
    if value == "yes" or not value.strip():
        return KEY_LABELS.get(key, key.title())
    return " ".join(w.capitalize() for w in re.split(r"[_\s]+", value.strip()) if w)


def _poi_category(tags) -> str | None:
    for key in POI_KEYS:
        v = tags.get(key)
        if v and v != "no":
            return _category(key, v)
    if tags.get("aeroway") == "aerodrome":
        return CATEGORIES[("aeroway", "aerodrome")]
    if tags.get("railway") == "station":
        return CATEGORIES[("railway", "station")]
    return None


def _population(tags) -> int:
    m = _POP.match(tags.get("population") or "")
    if not m:
        return 0
    digits = re.sub(r"[^0-9]", "", m.group(1).split(".")[0])
    return int(digits) if digits else 0


def place_weight(place: str, population: int) -> float:
    base = PLACE_TYPES[place][1]
    return round(min(1.0, base + 0.4 * min(1.0, math.log10(1 + max(0, population)) / 7.0)), 4)


def _ref_name(ref: str) -> str:
    """A road named only by its ref: the first ref, interstates written "I-75" as signs show them."""
    first = ref.split(";")[0].strip()
    m = re.fullmatch(r"(?i)i[\s-]*(\d+[a-z]?)", first)
    return f"I-{m.group(1).upper()}" if m else first


def _length_m(shape) -> float:
    k = math.cos(math.radians(shape[0][1]))
    deg = sum(math.hypot((b[0] - a[0]) * k, b[1] - a[1]) for a, b in zip(shape, shape[1:]))
    return math.radians(deg) * EARTH_KM * 1000.0


class _Collector:
    def __init__(self):
        self.rows: list[Row] = []
        self.wkb = osmium.geom.WKBFactory()

    def _add_tagged(self, tags, lat: float, lon: float, area: bool) -> None:
        name = tags.get("name")
        hn, street = tags.get("addr:housenumber"), tags.get("addr:street")
        city = tags.get("addr:city") or None
        lat, lon = round(lat, 6), round(lon, 6)
        place = tags.get("place")
        if not area and place in PLACE_TYPES and name:
            cat = PLACE_TYPES[place][0]
            self.rows.append(Row(name, None, None, None, "place", cat, lat, lon, place_weight(place, _population(tags))))
            return
        poi = _poi_category(tags) if name else None
        if poi:
            self.rows.append(Row(name, hn, street, city, "poi", poi, lat, lon, 0.0))
        if hn and street:
            # A named building is listed by its name; any other address by its number and street.
            own = name if name and not poi else f"{hn} {street}"
            self.rows.append(Row(own, hn, street, city, "address", None, lat, lon, 0.0))

    def node(self, n) -> None:
        if n.location.valid() and len(n.tags):
            self._add_tagged(n.tags, n.location.lat, n.location.lon, area=False)

    def way(self, w) -> None:
        hw = w.tags.get("highway")
        if hw not in STREET_HIGHWAYS or w.tags.get("area") == "yes":
            return
        name, ref = w.tags.get("name"), w.tags.get("ref")
        if not name and not ref:
            return
        shape = [(nd.location.lon, nd.location.lat) for nd in w.nodes if nd.location.valid()]
        if len(shape) < 2:
            return
        lon, lat = midpoint(shape)
        label = name or _ref_name(ref)
        self.rows.append(Row(label, None, label, None, "street", None, round(lat, 6), round(lon, 6), 0.0,
                             ref=ref or None, length_m=_length_m(shape)))

    def area(self, a) -> None:
        tags = a.tags
        if not (("name" in tags and (_poi_category(tags) or "building" in tags))
                or ("addr:housenumber" in tags and "addr:street" in tags)):
            return
        try:
            geom = shapely.from_wkb(self.wkb.create_multipolygon(a))
        except RuntimeError:
            return  # broken multipolygon
        c = geom.centroid if geom.area > 0 else geom.representative_point()
        if c.is_empty:
            return
        self._add_tagged(tags, c.y, c.x, area=True)


def collect_rows(pbf: Path) -> list[Row]:
    """Every search row of the extract, one street row per named way piece (assign_cities joins the pieces)."""
    c = _Collector()
    fp = osmium.FileProcessor(str(pbf)).with_locations().with_areas()
    for o in fp:
        if o.is_node():
            c.node(o)
        elif o.is_way():
            c.way(o)
        elif o.is_area():
            c.area(o)
    return c.rows


def _boundaries_and_places(pbf: Path):
    wkb = osmium.geom.WKBFactory()
    bounds, places = [], []
    # Only boundary relations become areas (review M9): assembling every building again would be a second full
    # area pass over a state. The nodes and ways are still read (places, and the ways the boundaries need).
    fp = osmium.FileProcessor(str(pbf)).with_areas(osmium.filter.TagFilter(("boundary", "administrative")))
    for o in fp:
        if o.is_node():
            if o.tags.get("place") in CITY_PLACES and o.tags.get("name") and o.location.valid():
                places.append((o.tags["name"], o.location.lon, o.location.lat))
        elif o.is_area():
            t = o.tags
            if t.get("boundary") == "administrative" and t.get("admin_level") == "8" and t.get("name"):
                try:
                    bounds.append((t["name"], shapely.from_wkb(wkb.create_multipolygon(o))))
                except RuntimeError:
                    continue
    return bounds, places


def _haversine_km(lat1, lon1, lat2, lon2):
    p1, p2 = np.radians(lat1), np.radians(lat2)
    dl, dp = np.radians(lon2 - lon1), p2 - p1
    h = np.sin(dp / 2) ** 2 + np.cos(p1) * np.cos(p2) * np.sin(dl / 2) ** 2
    return 2 * EARTH_KM * np.arcsin(np.sqrt(h))


def assign_cities(rows: list[Row], pbf: Path) -> None:
    """Fill each row's city (addr:city, else the smallest admin_level 8 boundary holding it, else the nearest city,
    town, village or hamlet node within 15 km), then keep one street row per (name, city): the middle of its
    longest piece. Changes `rows` in place."""
    bounds, places = _boundaries_and_places(pbf)
    todo = [i for i, r in enumerate(rows) if not r.city]
    if todo:
        lons = np.array([rows[i].lon for i in todo])
        lats = np.array([rows[i].lat for i in todo])
        pts = shapely.points(lons, lats)
        found: dict[int, str] = {}
        if bounds:
            geoms = [g for _, g in bounds]
            areas = np.array([g.area for g in geoms])
            tree = shapely.STRtree(geoms)
            src, dst = tree.query(pts, predicate="within")
            best: dict[int, int] = {}
            for s, d in zip(src.tolist(), dst.tolist()):
                if s not in best or areas[d] < areas[best[s]]:
                    best[s] = d
            found = {s: bounds[d][0] for s, d in best.items()}
        rest = [k for k in range(len(todo)) if k not in found]
        if places and rest:
            k0 = math.cos(math.radians(float(np.mean(lats))))
            plon = np.array([p[1] for p in places])
            plat = np.array([p[2] for p in places])
            tree = shapely.STRtree(shapely.points(plon * k0, plat))
            q = shapely.points(lons[rest] * k0, lats[rest])
            limit_deg = math.degrees(CITY_RADIUS_KM * 1.2 / EARTH_KM)
            src, dst = tree.query_nearest(q, max_distance=limit_deg)
            for s, d in zip(src.tolist(), dst.tolist()):
                k = rest[s]
                if k in found:
                    continue
                if _haversine_km(lats[k], lons[k], plat[d], plon[d]) <= CITY_RADIUS_KM:
                    found[k] = places[d][0]
        for k, city in found.items():
            rows[todo[k]].city = city
    # One street row per (name, city), at the middle of the longest piece; its refs are joined.
    streets: dict[tuple[str, str | None], Row] = {}
    refs: dict[tuple[str, str | None], list[str]] = {}
    out = []
    for r in rows:
        if r.kind != "street":
            out.append(r)
            continue
        key = (r.name, r.city)
        for ref in (r.ref or "").split(";"):
            if ref.strip() and ref.strip() not in refs.setdefault(key, []):
                refs[key].append(ref.strip())
        if key not in streets:
            streets[key] = r
            out.append(r)
        elif r.length_m > streets[key].length_m:
            keep = streets[key]
            keep.lat, keep.lon, keep.length_m = r.lat, r.lon, r.length_m
    for key, r in streets.items():
        r.ref = ";".join(refs.get(key, [])) or None
    rows[:] = out


# --- search.sqlite writer (plan Task 29) ---

ABBREVIATIONS: dict[str, str] = {
    "st": "street", "rd": "road", "ave": "avenue", "av": "avenue", "blvd": "boulevard", "dr": "drive",
    "ln": "lane", "hwy": "highway", "pkwy": "parkway", "fwy": "freeway", "expy": "expressway", "ct": "court",
    "pl": "place", "sq": "square", "cir": "circle", "ter": "terrace", "trl": "trail", "xing": "crossing",
    "n": "north", "s": "south", "e": "east", "w": "west",
    "ne": "northeast", "nw": "northwest", "se": "southeast", "sw": "southwest",
    "mt": "mount", "ft": "fort", "i": "interstate", "us": "us", "sr": "state route", "co": "county",
}
# Long → short for contracted forms; only single-word long forms, and "us" stays as it is.
_CONTRACT = {v: k for k, v in ABBREVIATIONS.items() if v != k and " " not in v and k not in ("av",)}
_MARKS = re.compile(r"[̀-ͯ]+")
_SPLIT = re.compile(r"[^0-9a-z]+")
_REF = re.compile(r"^([a-z]+)\s*([0-9]+[a-z]?)$")
STATE_PREFIXES = {"ga", "sr", "al", "fl", "tn", "nc", "sc"}


def _tokens(text: str) -> list[str]:
    import unicodedata

    plain = _MARKS.sub("", unicodedata.normalize("NFKD", text)).lower()
    return [t for t in _SPLIT.split(plain) if t]


def alt_forms(text: str) -> str:
    """The text's expanded and contracted forms ("Peachtree St NE" → "peachtree street northeast peachtree st ne"),
    lowercase and without diacritics, space-joined, each form once."""
    toks = _tokens(text)
    forms = []
    for form in (" ".join(ABBREVIATIONS.get(t, t) for t in toks), " ".join(_CONTRACT.get(t, t) for t in toks)):
        if form and form not in forms:
            forms.append(form)
    return " ".join(forms)


def ref_forms(ref: str | None) -> str:
    """Searchable forms of road numbers ("I 75" → "i75 i 75 interstate 75 interstate75"; "GA 78" → "ga78 ...
    highway 78 highway78 hwy78 sr78 state route 78"), so "I-75", "i75", "Highway 78" and "hwy 78" find the road."""
    out: list[str] = []
    for part in (ref or "").split(";"):
        m = _REF.match(" ".join(_tokens(part)))
        if not m:
            if part.strip():
                out.append(" ".join(_tokens(part)))
            continue
        p, n = m.groups()
        forms = [f"{p}{n}", f"{p} {n}"]
        if p == "i":
            forms += [f"interstate {n}", f"interstate{n}"]
        elif p == "us" or p in STATE_PREFIXES:
            forms += [f"highway {n}", f"highway{n}", f"hwy{n}"]
            if p != "us":
                forms += [f"sr{n}", f"state route {n}"]
        elif p in ("cr", "co"):
            forms += [f"county road {n}"]
        out += [f for f in forms if f not in out]
    return " ".join(out)


def _other_forms(text: str | None) -> list[str]:
    """alt_forms without the plain form: the name and street columns already hold it (review M8), and the
    tokenizer drops diacritics itself."""
    if not text:
        return []
    plain = " ".join(_tokens(text))
    toks = _tokens(text)
    forms = [" ".join(ABBREVIATIONS.get(t, t) for t in toks), " ".join(_CONTRACT.get(t, t) for t in toks)]
    return [f for f in forms if f and f != plain]


def alt_for(row: Row) -> str:
    """The row's `alt` text: only forms that differ from its name and street, plus its road number forms."""
    parts = _other_forms(row.name)
    if row.street and row.street != row.name:
        parts += _other_forms(row.street)
    parts.append(ref_forms(row.ref))
    seen, out = set(), []
    for p in parts:
        if p and p not in seen:
            seen.add(p)
            out.append(p)
    return " ".join(out)


def write_search_db(rows: list[Row], path: Path, version: str) -> None:
    """search.sqlite from packs/schema/search.sql: entries (with alt), the abbreviation table, the FTS index rebuilt
    and optimized, then VACUUM. Rollback-journal mode, so the phone can open it read-only."""
    import sqlite3

    from . import schema

    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.unlink(missing_ok=True)
    con = sqlite3.connect(tmp)
    try:
        con.execute("PRAGMA journal_mode=DELETE")
        con.executescript(schema.sql("search"))
        con.executemany("INSERT INTO meta(k, v) VALUES (?, ?)", [("format", "1"), ("version", version)])
        con.executemany(
            "INSERT INTO entries(id, name, housenumber, street, city, kind, category, lat, lon, weight, alt) "
            "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            [(i, r.name, r.housenumber, r.street, r.city, r.kind, r.category, r.lat, r.lon, r.weight, alt_for(r) or None)
             for i, r in enumerate(rows, start=1)],
        )
        con.executemany("INSERT INTO abbreviations(short, long) VALUES (?, ?)", sorted(ABBREVIATIONS.items()))
        con.execute("INSERT INTO entries_fts(entries_fts) VALUES('rebuild')")
        con.execute("INSERT INTO entries_fts(entries_fts) VALUES('optimize')")
        con.commit()
        con.execute("VACUUM")
    finally:
        con.close()
    tmp.replace(path)
