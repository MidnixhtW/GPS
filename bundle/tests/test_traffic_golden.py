"""Golden traffic files for the phone's traffic.tar writer (plan Task 42).

Writes android/core/src/test/resources/traffic/:
  golden-zeroed.tar   the fixture pack's traffic.tar as built (every speed slot zero)
  golden-speeds.tar   the same file after the hub's own writer code set three known segments to 20, 45 and 90 km/h
                      and stamped their tiles' last-update time (hub/examples/write_test_speeds.rs)
  golden-speeds.json  which segments (key, edge id), the speeds and the time, for TrafficTarTest.kt
The Kotlin port (core/traffic/TrafficTar.kt) must reproduce golden-speeds.tar byte for byte from golden-zeroed.tar.

valhalla_build_extract stamps tar times, so a fresh fixture build gives new bytes: the goldens are written when they
are missing or PN_UPDATE_GOLDENS=1 is set, and every run checks that the hub's writer still turns the committed
golden-zeroed.tar into the committed golden-speeds.tar.
"""

import csv
import gzip
import io
import json
import struct
import subprocess

import os

from conftest import HUB, REPO

OUT = REPO / "android/core/src/test/resources/traffic"
SPEEDS = (20, 45, 90)
SECS = 1_797_000_000


def edge_ref(graph_id: int) -> tuple[int, int]:
    """hub/src/traffic/mod.rs edge_ref: (tile_id, local)."""
    return ((graph_id >> 3) & 0x3FFFFF) << 3 | (graph_id & 7), (graph_id >> 25) & 0x1FFFFF


def tiles(b: bytes) -> dict[int, tuple[int, int]]:
    """index.bin entries: tile id -> (data offset, edge count)."""
    size = int(b[124:136].strip(b"\0 "), 8)
    out = {}
    for at in range(512, 512 + size, 16):
        offset, tile_id, _ = struct.unpack_from("<QII", b, at)
        out[tile_id] = (offset, struct.unpack_from("<I", b, offset + 16)[0])
    return out


def hub_write(path, speeds, secs):
    items = [f"{s['edge_id']}={s['speed_kmh']}" for s in speeds]
    subprocess.run(["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "write_test_speeds", "--",
                    str(path), str(secs), *items], check=True)


def test_hub_writer_matches_committed_goldens(tmp_path):
    """The cross-check the phone's port relies on: the hub's writer, run today, gives the committed golden bytes."""
    if not (OUT / "golden-speeds.json").exists():
        return  # first run: test_golden_traffic_files writes them
    spec = json.loads((OUT / "golden-speeds.json").read_text())
    work = tmp_path / "traffic.tar"
    work.write_bytes((OUT / "golden-zeroed.tar").read_bytes())
    hub_write(work, spec["speeds"], spec["unix_secs"])
    assert work.read_bytes() == (OUT / "golden-speeds.tar").read_bytes()


def test_golden_traffic_files(fixture_pack, tmp_path):
    manifest = json.loads((fixture_pack / "manifest.json").read_text())
    traffic = next(f for f in manifest["files"] if "traffic" in f["url"])
    zeroed = gzip.decompress((fixture_pack / traffic["url"]).read_bytes())
    segs = next(f for f in manifest["files"] if "segments" in f["url"])
    text = gzip.decompress((fixture_pack / segs["url"]).read_bytes()).decode()
    body = list(csv.DictReader(io.StringIO("".join(l for l in text.splitlines(True) if not l.startswith("#")))))
    index = tiles(zeroed)
    # Three segments on distinct edges, each in a tile of the file; spread over the list so more than one tile is hit
    # when the fixture has several.
    chosen, seen = [], set()
    for row in sorted(body, key=lambda r: (edge_ref(int(r["edge_id"]))[0], r["key"]), reverse=True):
        e = int(row["edge_id"])
        tile, local = edge_ref(e)
        if e in seen or tile not in index or local >= index[tile][1]:
            continue
        seen.add(e)
        chosen.append(row)
        if len(chosen) == 3:
            break
    assert len(chosen) == 3, "fixture has fewer than three usable segments"
    # Every speed slot of the built file is zero.
    for offset, edges in index.values():
        assert zeroed[offset + 32:offset + 32 + 8 * edges] == bytes(8 * edges)

    speeds = [{"key": r["key"], "edge_id": int(r["edge_id"]), "speed_kmh": kmh} for r, kmh in zip(chosen, SPEEDS)]
    work = tmp_path / "traffic.tar"
    work.write_bytes(zeroed)
    hub_write(work, speeds, SECS)
    written = work.read_bytes()
    assert len(written) == len(zeroed)
    # Only the three slots and the touched tiles' last-update words changed.
    changed = {i // 8 * 8 for i in range(len(zeroed)) if zeroed[i] != written[i]}
    want = set()
    for r in chosen:
        tile, local = edge_ref(int(r["edge_id"]))
        want.add(index[tile][0] + 32 + 8 * local)
        want.add(index[tile][0] + 8)
    assert changed == want

    if (OUT / "golden-speeds.json").exists() and not os.environ.get("PN_UPDATE_GOLDENS"):
        return
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "golden-zeroed.tar").write_bytes(zeroed)
    (OUT / "golden-speeds.tar").write_bytes(written)
    (OUT / "golden-speeds.json").write_text(json.dumps({"unix_secs": SECS, "speeds": speeds}, indent=1) + "\n")
