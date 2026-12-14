"""The traffic probe pair (plan Task 31, spec §7.4): a short stretch of one road whose route the app slows to
5 km/h in its traffic file, to see whether this phone's Valhalla reads live speeds."""

from __future__ import annotations

import json
import math
import random
from collections import defaultdict
from pathlib import Path

import shapely
from shapely.geometry import LineString
from shapely.ops import substring
from valhalla import Actor

from ..segment_index import Segment

EARTH_M = 6371008.8
STRICT_CLASSES = ("primary", "secondary")
CLASS_ORDER = ("motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "service_other")
SLOWDOWN = 1.5  # an alternative this much slower (or none) means a real slowdown changes the route's time
MAX_TRIES = 200


def _len_m(shape) -> float:
    k = math.cos(math.radians(shape[0][1]))
    return sum(math.hypot((b[0] - a[0]) * k, b[1] - a[1]) for a, b in zip(shape, shape[1:])) * math.radians(1) * EARTH_M


def _way_length(segs: list[Segment]) -> float:
    """The way's length: each piece once, whichever directions it has."""
    seen, total = set(), 0.0
    for s in segs:
        ends = frozenset((tuple(s.shape[0]), tuple(s.shape[-1]), len(s.shape)))
        if ends not in seen:
            seen.add(ends)
            total += _len_m(s.shape)
    return total


def _ends(segs: list[Segment]):
    pts = {tuple(p) for s in segs for p in (s.shape[0], s.shape[-1])}
    pairs = [(a, b) for a in pts for b in pts if a < b]
    if not pairs:
        return None
    return max(pairs, key=lambda ab: (math.dist(ab[0], ab[1]), ab))


def _route(actor: Actor, a, b, exclude=None):
    req = {"locations": [{"lat": a[1], "lon": a[0]}, {"lat": b[1], "lon": b[0]}], "costing": "auto"}
    if exclude:
        req["exclude_polygons"] = [exclude]
    try:
        return json.loads(actor.route(json.dumps(req)))["trip"]["legs"][0]
    except (RuntimeError, KeyError, IndexError, ValueError):
        return None


def _edges(actor: Actor, shape: str) -> list[int] | None:
    req = {"encoded_polyline": shape, "costing": "auto", "shape_match": "edge_walk",
           "filters": {"attributes": ["edge.id"], "action": "include"}}
    try:
        return [e["id"] for e in json.loads(actor.trace_attributes(json.dumps(req)))["edges"]]
    except (RuntimeError, KeyError, ValueError):
        return None


def _middle_polygon(a, b, segs: list[Segment]) -> list[list[float]] | None:
    """A thin ring around the middle 70 % of the way, from a towards b, so an alternative must leave it."""
    line = _chain_line(a, b, segs)
    if line is None:
        return None
    k = math.cos(math.radians(a[1])) * math.radians(1) * EARTH_M
    m = math.radians(1) * EARTH_M
    local = shapely.transform(line, lambda xy: xy * [k, m])
    mid = substring(local, 0.15, 0.85, normalized=True).buffer(5.0, quad_segs=2)
    ring = shapely.transform(mid, lambda xy: xy / [k, m]).exterior.coords
    return [[round(x, 7), round(y, 7)] for x, y in ring]


def _chain_line(a, b, segs: list[Segment]) -> LineString | None:
    """The way's pieces joined from a to b (any direction a piece was built in)."""
    pieces = {}
    for s in segs:
        p, q = tuple(s.shape[0]), tuple(s.shape[-1])
        pieces.setdefault(frozenset((p, q)), list(map(tuple, s.shape)))
    out, here, used = [a], a, set()
    while here != b:
        nxt = None
        for ends, shape in pieces.items():
            if ends in used or here not in ends:
                continue
            nxt = (ends, shape if shape[0] == here else list(reversed(shape)))
            break
        if nxt is None:
            return None
        used.add(nxt[0])
        out += nxt[1][1:]
        here = out[-1]
    return LineString(out) if len(out) >= 2 else None


def pick_probe(config: Path, segments: list[Segment], seed: int = 0, *, relaxed: bool = False) -> dict | None:
    """A from/to pair on one road and the keys of the segments its route uses, or None (the app then uses "reopen"
    mode). Real packs: a primary or secondary way 1-3 km long; `relaxed` (the fixture): any way over 50 m, faster
    classes first. A candidate is kept when its route uses only that way's segments, and the best route that leaves
    the way's middle is missing or at least 1.5× slower. `seed` orders candidates of the same class."""
    by_way: dict[int, list[Segment]] = defaultdict(list)
    for s in segments:
        by_way[s.way_id].append(s)
    candidates = []
    for way_id in sorted(by_way):
        segs = by_way[way_id]
        cls = segs[0].road_class
        length = _way_length(segs)
        if relaxed:
            if length > 50:
                rank = CLASS_ORDER.index(cls) if cls in CLASS_ORDER else len(CLASS_ORDER)
                candidates.append((rank, way_id))
        elif cls in STRICT_CLASSES and 1000 <= length <= 3000:
            candidates.append((STRICT_CLASSES.index(cls), way_id))
    if not candidates:
        return None
    rng = random.Random(seed)
    groups: dict[int, list[int]] = defaultdict(list)
    for rank, way_id in candidates:
        groups[rank].append(way_id)
    order = []
    for rank in sorted(groups):
        ids = sorted(groups[rank])
        rng.shuffle(ids)
        order += ids
    actor = Actor(str(config))
    for way_id in order[:MAX_TRIES]:
        segs = by_way[way_id]
        ends = _ends(segs)
        if ends is None:
            continue
        keys_by_edge = {s.edge_id: s.key for s in segs}
        for a, b in (ends, ends[::-1]):
            base = _route(actor, a, b)
            if base is None:
                continue
            edges = _edges(actor, base["shape"])
            if not edges or any(e not in keys_by_edge for e in edges):
                continue
            ring = _middle_polygon(a, b, segs)
            if ring is None:
                continue
            alt = _route(actor, a, b, exclude=ring)
            if alt is not None and alt["summary"]["time"] < SLOWDOWN * base["summary"]["time"]:
                continue
            return {"from": [round(a[1], 6), round(a[0], 6)], "to": [round(b[1], 6), round(b[0], 6)],
                    "segments": [keys_by_edge[e] for e in edges]}
    return None
