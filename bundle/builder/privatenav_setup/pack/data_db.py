"""data.sqlite: road segments by zoom-12 tile and places, for the phone (plan Task 27, spec §7.2)."""

from __future__ import annotations

import sqlite3
from pathlib import Path

from ..places import Place, _item
from ..segment_index import Segment, polyline6, tile12
from . import schema


def write_data_db(segments: list[Segment], places: list[Place], path: Path, version: str) -> None:
    """Segments with their stable keys, every zoom-12 tile each shape touches (the same rule as segment tiles), and
    places with the place-tile fields. `s` (charging sockets) is comma-joined; `d` (camera direction) is whole
    degrees. Rollback-journal mode, vacuumed, so the phone can open it read-only."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.unlink(missing_ok=True)
    con = sqlite3.connect(tmp)
    try:
        con.execute("PRAGMA journal_mode=DELETE")
        con.executescript(schema.sql("data"))
        con.executemany("INSERT INTO meta(k, v) VALUES (?, ?)", [("format", "1"), ("version", version)])
        con.executemany(
            "INSERT INTO segments(key, way_id, idx, edge_id, road_class, tile_x, tile_y, shape) VALUES (?,?,?,?,?,?,?,?)",
            [(s.key, s.way_id, s.index, s.edge_id, s.road_class, s.tile_x, s.tile_y, polyline6(s.shape)) for s in segments],
        )
        tiles = set()
        for s in segments:
            for t in {(s.tile_x, s.tile_y)} | {tile12(lat, lon) for lon, lat in s.shape}:
                tiles.add((t[0], t[1], s.key))
        con.executemany("INSERT INTO segment_tiles(tile_x, tile_y, key) VALUES (?,?,?)", sorted(tiles))
        rows = []
        for p in places:
            item = _item(p)
            tx, ty = tile12(item["lat"], item["lon"])
            s = ",".join(item["s"]) if item.get("s") else None
            rows.append((item["k"], item["lat"], item["lon"], item.get("n"), item.get("m"), s, item.get("d"), tx, ty))
        con.executemany("INSERT INTO places(k, lat, lon, n, m, s, d, tile_x, tile_y) VALUES (?,?,?,?,?,?,?,?,?)", rows)
        con.commit()
        con.execute("VACUUM")
    finally:
        con.close()
    tmp.replace(path)
