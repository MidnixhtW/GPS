"""Segment index and segment tiles: the identity contract between hub and app.

Every directed edge a car may drive is a segment `(way_id, index)`: edges of
one OSM way, sorted by GraphId value, numbered from 0. The hub reads
segments.csv; the app fetches segment tiles by zoom-12 tile."""

from __future__ import annotations

import gzip
import json
import math
import struct
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path

from valhalla import Actor
from valhalla.baldr import GraphId
from valhalla.baldr.utils import GraphUtils

Point = tuple[float, float]  # (lon, lat)


@dataclass
class Segment:
    way_id: int
    index: int
    edge_id: int
    road_class: str
    tile_x: int
    tile_y: int
    shape: list[Point]


def tile12(lat: float, lon: float) -> tuple[int, int]:
    """Zoom-12 slippy-map tile, same formula as the hub's `tile_for`."""
    n = 4096
    latr = math.radians(lat)
    x = math.floor((lon + 180.0) / 360.0 * n)
    y = math.floor((1.0 - math.log(math.tan(latr) + 1.0 / math.cos(latr)) / math.pi) / 2.0 * n)
    return min(max(x, 0), n - 1), min(max(y, 0), n - 1)


def midpoint(shape: list[Point]) -> Point:
    """Point halfway along the shape (equirectangular distances)."""
    if len(shape) == 1:
        return shape[0]
    k = math.cos(math.radians(shape[0][1]))
    legs = [math.hypot((b[0] - a[0]) * k, b[1] - a[1]) for a, b in zip(shape, shape[1:])]
    half = sum(legs) / 2.0
    for (a, b), d in zip(zip(shape, shape[1:]), legs):
        if half <= d and d > 0:
            t = half / d
            return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
        half -= d
    return shape[-1]


def _tile_ids(config: dict) -> list[int]:
    """Tile ids from index.bin of the routing tile extract."""
    with open(config["mjolnir"]["tile_extract"], "rb") as f:
        head = f.read(512)
        size = int(head[124:136].strip(b"\0 ") or b"0", 8)
        index = f.read(size)
    return sorted(struct.unpack_from("<QLL", index, i)[1] for i in range(0, len(index), 16))


def build_segments(config: Path, batch: int = 500) -> list[Segment]:
    cfg = json.loads(Path(config).read_text())
    graph = GraphUtils(str(config))
    actor = Actor(str(config))
    edges: list[tuple[GraphId, list[Point], Point]] = []
    for tile in _tile_ids(cfg):
        base = GraphId(tile)
        count = graph.get_graph_tile_header(base).directededgecount
        for i in range(count):
            gid = GraphId(base.tileid(), base.level(), i)
            shape = [tuple(p) for p in graph.get_edge_shape(gid)]
            if shape:
                edges.append((gid, shape, midpoint(shape)))

    kept: dict[int, list[tuple[int, str, list[Point], Point]]] = defaultdict(list)
    for start in range(0, len(edges), batch):
        chunk = edges[start : start + batch]
        req = {
            "locations": [{"lon": m[0], "lat": m[1]} for _, _, m in chunk],
            "costing": "auto",
            "verbose": True,
        }
        results = json.loads(actor.locate(json.dumps(req)))
        for (gid, shape, mid), result in zip(chunk, results):
            for e in result.get("edges") or []:
                if e["edge_id"]["value"] == gid.value:
                    kept[e["edge_info"]["way_id"]].append(
                        (gid.value, e["edge"]["classification"]["classification"], shape, mid)
                    )
                    break

    segments = []
    for way_id in sorted(kept):
        for index, (edge_id, cls, shape, mid) in enumerate(sorted(kept[way_id], key=lambda x: x[0])):
            tx, ty = tile12(mid[1], mid[0])
            segments.append(Segment(way_id, index, edge_id, cls, tx, ty, shape))
    return segments


def write_csv(segments: list[Segment], path: Path, version: str) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    with open(tmp, "w") as f:
        f.write(f"# version={version}\nway_id,index,edge_id,road_class,tile_x,tile_y\n")
        for s in segments:
            f.write(f"{s.way_id},{s.index},{s.edge_id},{s.road_class},{s.tile_x},{s.tile_y}\n")
    tmp.replace(path)


def polyline6(points: list[Point], precision: int = 6) -> str:
    """Encoded polyline (lat, lon order on the wire) of (lon, lat) points."""
    factor = 10**precision
    out, prev = [], (0, 0)
    for lon, lat in points:
        cur = (round(lat * factor), round(lon * factor))
        for delta in (cur[0] - prev[0], cur[1] - prev[1]):
            v = ~(delta << 1) if delta < 0 else delta << 1
            while v >= 0x20:
                out.append(chr((0x20 | (v & 0x1F)) + 63))
                v >>= 5
            out.append(chr(v + 63))
        prev = cur
    return "".join(out)


def write_tiles(segments: list[Segment], www: Path, version: str) -> int:
    """Write www/segments/<version>/12/<x>/<y>.json (+ .json.gz) for every
    zoom-12 tile touched by a shape vertex or midpoint; returns the count."""
    tiles: dict[tuple[int, int], list[dict]] = defaultdict(list)
    for s in segments:
        item = {"w": s.way_id, "i": s.index, "c": s.road_class, "g": polyline6(s.shape)}
        touched = {(s.tile_x, s.tile_y)} | {tile12(lat, lon) for lon, lat in s.shape}
        for t in touched:
            tiles[t].append(item)
    root = Path(www) / "segments" / version / "12"
    for (x, y), items in sorted(tiles.items()):
        d = root / str(x)
        d.mkdir(parents=True, exist_ok=True)
        body = json.dumps({"version": version, "segments": items}, separators=(",", ":")).encode()
        (d / f"{y}.json").write_bytes(body)
        (d / f"{y}.json.gz").write_bytes(gzip.compress(body, mtime=0))
    return len(tiles)
