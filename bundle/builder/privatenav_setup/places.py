"""Place tiles: OSM fuel stations, charging stations, parking and, only when
the host allows it, speed and red-light cameras, written as
www/places/<version>/12/<x>/<y>.json (+ .json.gz). The app fetches them with
the same zoom-12 tile plan it uses for reports, and does all matching on the
phone."""

from __future__ import annotations

import gzip
import json
import re
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path

import osmium

from .segment_index import tile12

# socket:* keys and the plain names the app shows.
SOCKETS = {
    "type1": "type1",
    "type1_combo": "ccs",
    "type2": "type2",
    "type2_combo": "ccs",
    "chademo": "chademo",
    "tesla_supercharger": "tesla_supercharger",
    "nacs": "nacs",
}
CLOSED_ACCESS = {"private", "no"}
_MAXSPEED = re.compile(r"^\s*(\d{1,3})\s*(mph)?\s*$")


@dataclass
class Place:
    k: str
    lat: float
    lon: float
    n: str | None = None
    m: int | None = None
    s: list[str] = field(default_factory=list)
    d: int | None = None  # camera: direction of travel it enforces, degrees from north (OSM direction)


def _maxspeed_kmh(value: str | None) -> int | None:
    match = _MAXSPEED.match(value or "")
    if not match:
        return None
    n = int(match.group(1))
    return round(n * 1.609344) if match.group(2) else n


_CARDINAL = {
    name: i * 22.5
    for i, name in enumerate(
        ["N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"]
    )
}


def _direction_deg(value: str | None) -> int | None:
    """OSM direction as whole degrees 0-359: a number or a compass point. Anything else
    (forward/backward, several values) is unknown, and the app then needs the camera right on the route."""
    v = (value or "").strip().upper()
    if v in _CARDINAL:
        return int(round(_CARDINAL[v])) % 360
    try:
        deg = float(v)
    except ValueError:
        return None
    if deg != deg or abs(deg) > 3600:
        return None
    return int(round(deg)) % 360


def _sockets(tags) -> list[str]:
    found = set()
    for key, name in SOCKETS.items():
        value = tags.get(f"socket:{key}")
        if value and value != "no" and value != "0":
            found.add(name)
    return sorted(found)


def _place(kind: str, tags, lat: float, lon: float) -> Place:
    name = tags.get("name") or tags.get("brand")
    return Place(
        k=kind,
        lat=round(lat, 5),
        lon=round(lon, 5),
        n=name,
        m=_maxspeed_kmh(tags.get("maxspeed")) if kind == "speed_camera" else None,
        s=_sockets(tags) if kind == "charging" else [],
        d=_direction_deg(tags.get("direction") or tags.get("camera:direction")) if kind.endswith("_camera") else None,
    )


def _kind(tags) -> str | None:
    amenity = tags.get("amenity")
    if amenity == "fuel":
        return "fuel"
    if amenity == "charging_station":
        return "charging"
    if amenity == "parking" and tags.get("access") not in CLOSED_ACCESS:
        return "parking"
    return None


class _Devices(osmium.SimpleHandler):
    """Pass 1: device nodes of enforcement relations, by camera kind."""

    def __init__(self):
        super().__init__()
        self.devices: dict[int, str] = {}

    def relation(self, r):
        if r.tags.get("type") != "enforcement":
            return
        kind = {"maxspeed": "speed_camera", "traffic_signals": "red_light_camera"}.get(r.tags.get("enforcement"))
        if kind is None:
            return
        for m in r.members:
            if m.type == "n" and m.role == "device":
                self.devices[m.ref] = kind


class _Places(osmium.SimpleHandler):
    def __init__(self, devices: dict[int, str], cameras: bool):
        super().__init__()
        self.devices = devices
        self.cameras = cameras
        self.places: list[Place] = []

    def node(self, n):
        if not n.location.valid():
            return
        lat, lon = n.location.lat, n.location.lon
        kind = _kind(n.tags)
        if kind:
            self.places.append(_place(kind, n.tags, lat, lon))
        if not self.cameras:
            return
        camera = "speed_camera" if n.tags.get("highway") == "speed_camera" else self.devices.get(n.id)
        if camera:
            self.places.append(_place(camera, n.tags, lat, lon))

    def way(self, w):
        kind = _kind(w.tags)
        if not kind or not w.is_closed():
            return
        pts = [(nd.location.lat, nd.location.lon) for nd in w.nodes if nd.location.valid()]
        if not pts:
            return
        lats = [p[0] for p in pts]
        lons = [p[1] for p in pts]
        self.places.append(_place(kind, w.tags, (min(lats) + max(lats)) / 2, (min(lons) + max(lons)) / 2))


def extract_places(pbf: Path, cameras: bool) -> list[Place]:
    devices = _Devices()
    if cameras:
        devices.apply_file(str(pbf))
    handler = _Places(devices.devices, cameras)
    handler.apply_file(str(pbf), locations=True)
    return handler.places


def _item(p: Place) -> dict:
    item = {"k": p.k, "lat": p.lat, "lon": p.lon}
    if p.n:
        item["n"] = p.n
    if p.m is not None:
        item["m"] = p.m
    if p.s:
        item["s"] = p.s
    if p.d is not None:
        item["d"] = p.d
    return item


def write_place_tiles(places: list[Place], www: Path, version: str) -> int:
    """Write one file per zoom-12 tile that holds a place; returns the count."""
    tiles: dict[tuple[int, int], list[dict]] = defaultdict(list)
    for p in places:
        tiles[tile12(p.lat, p.lon)].append(_item(p))
    root = Path(www) / "places" / version / "12"
    for (x, y), items in sorted(tiles.items()):
        d = root / str(x)
        d.mkdir(parents=True, exist_ok=True)
        body = json.dumps({"version": version, "places": items}, separators=(",", ":")).encode()
        (d / f"{y}.json").write_bytes(body)
        (d / f"{y}.json.gz").write_bytes(gzip.compress(body, mtime=0))
    return len(tiles)
