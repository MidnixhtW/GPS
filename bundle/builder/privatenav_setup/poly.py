"""Coverage polygon from a Geofabrik/Osmosis .poly boundary file."""

from __future__ import annotations

import math

Point = tuple[float, float]


def parse_poly(text: str) -> list[list[Point]]:
    """Outer rings as (lon, lat); rings named with a leading '!' are holes
    and are dropped (coverage only needs the outline)."""
    lines = [l.strip() for l in text.splitlines() if l.strip()]
    rings: list[list[Point]] = []
    i = 1  # first line is the file's name
    while i < len(lines) and lines[i] != "END":
        hole = lines[i].startswith("!")
        i += 1
        ring: list[Point] = []
        while i < len(lines) and lines[i] != "END":
            lon, lat = (float(v) for v in lines[i].split()[:2])
            ring.append((lon, lat))
            i += 1
        i += 1  # this ring's END
        if not hole and len(ring) >= 3:
            if ring[0] != ring[-1]:
                ring.append(ring[0])
            rings.append(ring)
    return rings


def _dist(p: Point, a: Point, b: Point) -> float:
    (x, y), (x1, y1), (x2, y2) = p, a, b
    dx, dy = x2 - x1, y2 - y1
    if dx == dy == 0:
        return math.hypot(x - x1, y - y1)
    t = max(0.0, min(1.0, ((x - x1) * dx + (y - y1) * dy) / (dx * dx + dy * dy)))
    return math.hypot(x - (x1 + t * dx), y - (y1 + t * dy))


def _dp(pts: list[Point], tol: float) -> list[Point]:
    if len(pts) < 3:
        return pts
    idx, dmax = 0, -1.0
    for k in range(1, len(pts) - 1):
        d = _dist(pts[k], pts[0], pts[-1])
        if d > dmax:
            idx, dmax = k, d
    if dmax <= tol:
        return [pts[0], pts[-1]]
    return _dp(pts[: idx + 1], tol)[:-1] + _dp(pts[idx:], tol)


def simplify(ring: list[Point], tol: float) -> list[Point]:
    """Douglas-Peucker on a closed ring: split at the vertex farthest from the
    first one and simplify both halves. Stays closed, with at least 4 points
    (3 distinct); a ring that would collapse is returned unchanged."""
    if ring[0] != ring[-1]:
        ring = ring + [ring[0]]
    if len(ring) <= 4:
        return list(ring)
    far = max(range(1, len(ring) - 1), key=lambda k: math.dist(ring[0], ring[k]))
    out = _dp(ring[: far + 1], tol)[:-1] + _dp(ring[far:], tol)
    return out if len(out) >= 4 else list(ring)


def _rounded(ring: list[Point]) -> list[list[float]]:
    out: list[list[float]] = []
    for lon, lat in ring:
        p = [round(lon, 4), round(lat, 4)]
        if not out or out[-1] != p:
            out.append(p)
    if out[0] != out[-1]:
        out.append(out[0])
    return out


def coverage_geojson(rings: list[list[Point]], tol: float = 0.005) -> dict:
    polys = [_rounded(simplify(r, tol)) for r in rings]
    if len(polys) == 1:
        return {"type": "Polygon", "coordinates": [polys[0]]}
    return {"type": "MultiPolygon", "coordinates": [[p] for p in polys]}
