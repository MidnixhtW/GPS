"""Valhalla routing build: tiles, admin areas, tile extract and the zeroed
live-traffic file the hub writes into."""

from __future__ import annotations

import json
import shutil
import subprocess
from pathlib import Path


def valhalla_config(data: Path, container: bool = False) -> dict:
    """Valhalla config for a build under `data`; paths are written as
    /data/... when the config is for a container that mounts `data` there."""
    root = Path("/data") if container else Path(data)
    v = root / "valhalla"
    out = subprocess.run(
        [
            "valhalla_build_config",
            "--mjolnir-tile-dir", str(v / "tiles"),
            "--mjolnir-tile-extract", str(v / "tiles.tar"),
            "--mjolnir-traffic-extract", str(v / "traffic.tar"),
            "--mjolnir-admin", str(v / "admins.sqlite"),
        ],
        check=True,
        capture_output=True,
        text=True,
    ).stdout
    cfg = json.loads(out)
    # Logs off: Valhalla would otherwise print request details.
    cfg["logging"] = {"type": "", "color": False}
    cfg["httpd"]["service"]["listen"] = "tcp://*:8002"
    return cfg


def build_routing(pbf: Path, data: Path) -> Path:
    """Build the routing graph for `pbf` into data/valhalla/ and return the
    config path. The loose tiles directory is removed once tiles.tar exists."""
    vdir = Path(data) / "valhalla"
    vdir.mkdir(parents=True, exist_ok=True)
    config = vdir / "valhalla.json"
    config.write_text(json.dumps(valhalla_config(data), indent=2) + "\n")
    quiet = {"check": True, "stdout": subprocess.DEVNULL}
    subprocess.run(["valhalla_build_admins", "-c", str(config), str(pbf)], **quiet)
    subprocess.run(["valhalla_build_tiles", "-c", str(config), str(pbf)], **quiet)
    subprocess.run(["valhalla_build_extract", "-c", str(config), "--with-traffic", "--overwrite"], **quiet)
    shutil.rmtree(vdir / "tiles", ignore_errors=True)
    return config
