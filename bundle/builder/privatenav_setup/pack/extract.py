"""The pack's area and its OSM extract (plan Task 25, spec §6.3).

The pack covers its states plus a buffer (25 km for Georgia). The pipeline downloads the states' and their neighbors'
Geofabrik extracts, merges them, and cuts the result at the buffered area, so tiles, search and routing all share it."""

from __future__ import annotations

import hashlib
import math
import shutil
import subprocess
import tempfile
import urllib.request
from pathlib import Path

import numpy as np
import osmium
import shapely
from shapely.geometry import MultiPolygon, Polygon
from shapely.ops import unary_union

from ..config import GEOFABRIK_US
from ..poly import coverage_geojson, parse_poly
from .definitions import PackDef

EARTH_M = 6371008.8  # mean Earth radius


class ExtractError(Exception):
    pass


def buffered_area(poly_text: str, km: float) -> dict:
    """The .poly's outer rings grown by `km` kilometres, as a GeoJSON MultiPolygon.

    The buffer is made in a local equirectangular projection centred on the area's centroid (metres), with round
    joins, then projected back and rounded and simplified as coverage_geojson does. Overlapping rings (several states)
    merge into one polygon.

    One projection scale serves the whole area, so `km` is exact at the centroid's latitude and drifts with the
    cosine of latitude away from it: across Georgia (30.4–35 °N) the east–west growth is about ±3 % (24.3–25.8 km
    for 25 km), and simplification can take up to 2 % more (review M10)."""
    rings = parse_poly(poly_text)
    if not rings:
        raise ExtractError("the boundary has no outer ring")
    shapes = unary_union([Polygon(r) for r in rings])
    c = shapes.centroid
    lon0, lat0 = c.x, c.y
    k = math.cos(math.radians(lat0))

    scale = np.array([math.radians(1) * EARTH_M * k, math.radians(1) * EARTH_M])
    origin = np.array([lon0, lat0])
    local = shapely.transform(shapes, lambda xy: (xy - origin) * scale)
    grown = shapely.transform(local.buffer(km * 1000.0, join_style="round", quad_segs=16), lambda xy: xy / scale + origin)
    polys = list(grown.geoms) if isinstance(grown, MultiPolygon) else [grown]
    outers = [[(x, y) for x, y in p.exterior.coords] for p in polys]
    # Simplify by at most 2 % of the buffer (and never more than coverage_geojson's default), so the cut keeps it.
    tol = min(0.005, km * 0.02 / (math.radians(1) * EARTH_M / 1000.0))
    g = coverage_geojson(outers, tol=tol)
    if g["type"] == "Polygon":
        g = {"type": "MultiPolygon", "coordinates": [g["coordinates"]]}
    return g


def write_poly(area: dict, path: Path) -> None:
    """Osmosis .poly of a GeoJSON Polygon or MultiPolygon: outer rings numbered, holes named with a leading '!'."""
    polys = [area["coordinates"]] if area["type"] == "Polygon" else area["coordinates"]
    lines, n = ["area"], 0
    for poly in polys:
        for i, ring in enumerate(poly):
            n += 1
            lines.append(str(n) if i == 0 else f"!{n}")
            lines += [f"   {lon:.7E}   {lat:.7E}" for lon, lat in ring]
            lines.append("END")
    lines.append("END")
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines) + "\n")


def _fetch(url: str, dest: Path) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": "private-nav-setup"})
    tmp = dest.with_name(dest.name + ".part")
    with urllib.request.urlopen(req, timeout=300) as r, open(tmp, "wb") as f:
        shutil.copyfileobj(r, f, 1 << 20)
    tmp.replace(dest)


def _md5(path: Path) -> str:
    h = hashlib.md5()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def download_sources(pdef: PackDef, dest: Path) -> list[Path]:
    """The states' and neighbors' Geofabrik extracts (MD5 checked), and the states' boundaries joined into
    dest/area-source.poly. A definition with a local `extract` downloads nothing and returns its files."""
    if pdef.extract is not None:
        return [pdef.extract, *pdef.extra_extracts]
    dest = Path(dest)
    dest.mkdir(parents=True, exist_ok=True)
    pbfs = []
    for state in pdef.states + pdef.neighbors:
        url = f"{GEOFABRIK_US}/{state}-latest.osm.pbf"
        md5_file = dest / f"{state}-latest.osm.pbf.md5"
        _fetch(url + ".md5", md5_file)
        expected = md5_file.read_text().split()[0].lower()
        part = dest / f"{state}-latest.osm.pbf.download"
        _fetch(url, part)
        got = _md5(part)
        if got != expected:
            part.unlink()
            raise ExtractError(f"{state}: extract MD5 {got} does not match {expected}")
        pbf = dest / f"{state}-latest.osm.pbf"
        part.replace(pbf)
        pbfs.append(pbf)
    sections = []
    for state in pdef.states:
        p = dest / f"{state}.poly"
        _fetch(f"{GEOFABRIK_US}/{state}.poly", p)
        sections.append(p.read_text())
    (dest / "area-source.poly").write_text(_join_polys(sections))
    return pbfs


def _join_polys(texts: list[str]) -> str:
    """Several .poly files as one, sections renumbered; a single file is kept byte for byte."""
    if len(texts) == 1:
        return texts[0]
    out, n = ["area"], 0
    for text in texts:
        lines = [l.strip() for l in text.splitlines() if l.strip()]
        i = 1
        while i < len(lines) and lines[i] != "END":
            n += 1
            out.append(f"!{n}" if lines[i].startswith("!") else str(n))
            i += 1
            while i < len(lines) and lines[i] != "END":
                out.append("   " + lines[i])
                i += 1
            out.append("END")
            i += 1
    out.append("END")
    return "\n".join(out) + "\n"


def osm_timestamp(files: list[Path]) -> str | None:
    """The data date: the oldest replication timestamp among the files' headers; a file without one (the fixture's
    .osm files) counts its newest object timestamp."""
    stamps = []
    for f in files:
        reader = osmium.io.Reader(str(f), osmium.osm.osm_entity_bits.NOTHING)
        try:
            ts = reader.header().get("osmosis_replication_timestamp") or None
        finally:
            reader.close()
        if ts is None:
            newest = None
            for o in osmium.FileProcessor(str(f)):
                t = o.timestamp
                if t is not None and t.year > 1970 and (newest is None or t > newest):
                    newest = t
            ts = newest.strftime("%Y-%m-%dT%H:%M:%SZ") if newest else None
        if ts:
            stamps.append(ts)
    return min(stamps) if stamps else None


def merge_and_cut(pbfs: list[Path], poly: Path, out: Path) -> Path:
    """osmium merge (when there is more than one input), then osmium extract -p poly --strategy complete_ways
    --set-bounds. The data date is written into the output header for later stages."""
    if shutil.which("osmium") is None:
        raise ExtractError("osmium-tool is not installed (apt-get install osmium-tool)")
    out = Path(out)
    out.parent.mkdir(parents=True, exist_ok=True)
    ts = osm_timestamp(pbfs)
    header = ["--output-header", f"osmosis_replication_timestamp={ts}"] if ts else []
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        inputs = []
        for i, f in enumerate(map(Path, pbfs)):
            if f.suffix == ".osm":  # a local XML fixture may not be sorted; Geofabrik's PBFs are
                sorted_f = Path(tmp) / f"sorted-{i}.osm.pbf"
                subprocess.run(["osmium", "sort", "--no-progress", str(f), "-o", str(sorted_f)],
                               check=True, stdout=subprocess.DEVNULL)
                f = sorted_f
            inputs.append(f)
        src = inputs[0]
        if len(inputs) > 1:
            src = Path(tmp) / "merged.osm.pbf"
            subprocess.run(["osmium", "merge", "--no-progress", *map(str, inputs), "-o", str(src)],
                           check=True, stdout=subprocess.DEVNULL)
        subprocess.run(["osmium", "extract", "--no-progress", "-p", str(poly), "--strategy", "complete_ways",
                        "--set-bounds", *header, "--overwrite", str(src), "-o", str(out)],
                       check=True, stdout=subprocess.DEVNULL)
    return out


def merge_local(files: list[Path], out: Path) -> Path:
    """Fixture fallback without osmium-tool: the local files merged in memory (sorted by type and id), not cut."""
    order = {"n": 0, "w": 1, "r": 2}
    objs = []
    for f in files:
        for o in osmium.FileProcessor(str(f)):
            objs.append((order[o.type_str()], o.id, o.replace()))
    objs.sort(key=lambda t: (t[0], t[1]))
    header = osmium.io.Header()
    ts = osm_timestamp(files)
    if ts:
        header.set("osmosis_replication_timestamp", ts)
    out = Path(out)
    out.unlink(missing_ok=True)
    with osmium.SimpleWriter(str(out), header=header) as w:
        for _, _, o in objs:
            w.add(o)
    return out


__all__ = ["buffered_area", "write_poly", "download_sources", "merge_and_cut", "merge_local", "osm_timestamp",
           "ExtractError"]
