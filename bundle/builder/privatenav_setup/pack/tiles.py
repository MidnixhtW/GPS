"""The pack's vector tiles (plan Task 30): Planetiler with the Protomaps basemap profile, or a one-tile stub."""

from __future__ import annotations

import gzip
import os
import subprocess
from pathlib import Path

from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import Writer

from ..poly import parse_poly

# A Mapbox Vector Tile holding one empty layer "earth" (version 2, extent 4096), written by hand:
# Tile.layers (field 3) → Layer{name (1) = "earth", extent (5) = 4096, version (15) = 2}.
_LAYER = b"\x0a\x05earth" + b"\x28\x80\x20" + b"\x78\x02"
EMPTY_EARTH_MVT = b"\x1a" + bytes([len(_LAYER)]) + _LAYER


class TilesError(Exception):
    pass


def default_command(heap: str, jar: str) -> list[str]:
    return ["java", f"-Xmx{heap}", "-jar", jar]


def _bounds(area_poly: Path) -> tuple[float, float, float, float]:
    pts = [p for ring in parse_poly(Path(area_poly).read_text()) for p in ring]
    return min(p[0] for p in pts), min(p[1] for p in pts), max(p[0] for p in pts), max(p[1] for p in pts)


def _write_stub(area_poly: Path, out: Path) -> None:
    w, s, e, n = _bounds(area_poly)
    tmp = out.with_name(out.name + ".tmp")
    with open(tmp, "wb") as f:
        writer = Writer(f)
        writer.write_tile(zxy_to_tileid(0, 0, 0), gzip.compress(EMPTY_EARTH_MVT, mtime=0))
        e7 = lambda v: int(round(v * 10_000_000))  # noqa: E731
        writer.finalize(
            {
                "tile_type": TileType.MVT,
                "tile_compression": Compression.GZIP,
                "min_lon_e7": e7(w), "min_lat_e7": e7(s), "max_lon_e7": e7(e), "max_lat_e7": e7(n),
                "center_zoom": 0, "center_lon_e7": e7((w + e) / 2), "center_lat_e7": e7((s + n) / 2),
            },
            {"name": "Private Nav stub tiles", "description": "One empty z0 tile (pipeline tests only).",
             "vector_layers": [{"id": "earth", "fields": {}, "minzoom": 0, "maxzoom": 0}]},
        )
    tmp.replace(out)


def build_tiles(pbf: Path, area_poly: Path, out: Path, *, stub: bool, heap: str = "3g",
                planetiler_cmd: list[str] | None = None) -> None:
    """Write `out` (.pmtiles). With `stub`, a valid PMTiles v3 file with one empty z0 tile over the area's bounds,
    so the rest of the pipeline is tested without Java. Otherwise Planetiler with the Protomaps basemap profile
    (`planetiler_cmd`, default `java -Xmx<heap> -jar $BASEMAPS_JAR`), clipped to `area_poly`; its Natural Earth and
    water polygons are cached in <out folder>/planetiler-sources."""
    out = Path(out)
    out.parent.mkdir(parents=True, exist_ok=True)
    if stub:
        _write_stub(area_poly, out)
        return
    cmd = planetiler_cmd or default_command(heap, os.environ.get("BASEMAPS_JAR", "/opt/basemap.jar"))
    work = out.parent / "planetiler"
    out.unlink(missing_ok=True)
    subprocess.run(
        [*cmd, f"--osm_path={pbf}", f"--polygon={area_poly}", "--download", f"--output={out}",
         f"--download_dir={work / 'sources'}", f"--tmpdir={work / 'tmp'}", "--force"],
        check=True,
    )
    if not out.is_file() or out.read_bytes()[:7] != b"PMTiles":
        raise TilesError(f"Planetiler wrote no PMTiles file at {out}")
