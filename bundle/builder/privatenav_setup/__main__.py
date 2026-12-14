"""Setup stages: python -m privatenav_setup <stage> --config <toml> --data <dir>."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import sys
import urllib.request
from datetime import UTC, datetime
from pathlib import Path

from .config import ConfigError, extract_urls, load_bundle_config
from .generate import build_info, caddy_env, hub_toml
from .poly import coverage_geojson, parse_poly


def _write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(text)
    tmp.replace(path)


def _write_private(path: Path, text: str, gid: int) -> None:
    """Write a file holding secrets: mode 0640, owner root, group `gid` when
    running as root. The mode is set before any content is written."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.unlink(missing_ok=True)
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        if os.geteuid() == 0:
            os.fchown(fd, 0, gid)
        os.fchmod(fd, 0o640)
        with os.fdopen(fd, "w") as f:
            fd = -1
            f.write(text)
    finally:
        if fd != -1:
            os.close(fd)
    tmp.replace(path)


def stage_prepare(cfg, data: Path) -> None:
    _write(data / "urls.json", json.dumps(extract_urls(cfg), indent=2) + "\n")
    _write(data / "bundle.env", caddy_env(cfg))


def _fetch(url: str, dest: Path) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": "private-nav-setup"})
    tmp = dest.with_name(dest.name + ".part")
    with urllib.request.urlopen(req, timeout=300) as r, open(tmp, "wb") as f:
        shutil.copyfileobj(r, f, 1 << 20)
    tmp.replace(dest)


def stage_download(cfg, data: Path) -> None:
    """Extract and boundary from urls.json; the PBF's MD5 must match."""
    urls = json.loads((data / "urls.json").read_text())
    md5_file = data / "extract.osm.pbf.md5"
    _fetch(urls["md5"], md5_file)
    expected = md5_file.read_text().split()[0].lower()
    part = data / "extract.osm.pbf.download"
    _fetch(urls["pbf"], part)
    h = hashlib.md5()
    with open(part, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    if h.hexdigest() != expected:
        part.unlink()
        raise SetupError(f"download: extract MD5 {h.hexdigest()} does not match {expected}; run setup again")
    part.replace(data / "extract.osm.pbf")
    if urls.get("poly"):
        _fetch(urls["poly"], data / "extract.poly")
    print(f"extract: {(data / 'extract.osm.pbf').stat().st_size // (1 << 20)} MiB, MD5 ok")


def load_or_make_build_info(cfg, data: Path) -> dict:
    path = data / "build.json"
    if path.exists():
        return json.loads(path.read_text())
    bi = build_info(cfg.state, data / "extract.osm.pbf", datetime.now(UTC))
    _write(path, json.dumps(bi, indent=2) + "\n")
    return bi


def stage_routing(cfg, data: Path) -> None:
    """Routing graph, traffic file, build facts, segment index and tiles, place tiles."""
    from .places import extract_places, write_place_tiles
    from .routing import build_routing
    from .segment_index import build_segments, write_csv, write_tiles

    config = build_routing(data / "extract.osm.pbf", data)
    bi = build_info(cfg.state, data / "extract.osm.pbf", datetime.now(UTC))
    # Whether the place tiles of this build hold cameras (finalize reads it).
    bi["cameras"] = cfg.camera_alerts
    _write(data / "build.json", json.dumps(bi, indent=2) + "\n")
    segments = build_segments(config)
    write_csv(segments, data / "segments.csv", bi["version"])
    tiles = write_tiles(segments, data / "www", bi["version"])
    print(f"{len(segments)} road segments, {tiles} segment tiles, version {bi['version']}")
    places = extract_places(data / "extract.osm.pbf", cameras=cfg.camera_alerts)
    place_tiles = write_place_tiles(places, data / "www", bi["version"])
    cameras = "with" if cfg.camera_alerts else "without"
    print(f"{len(places)} places ({cameras} cameras), {place_tiles} place tiles")


def _bounds_rings(pbf: Path) -> list:
    """Coverage from the extract's bounding box (no .poly, e.g. extract_url)."""
    import osmium

    reader = osmium.io.Reader(str(pbf), osmium.osm.osm_entity_bits.NOTHING)
    try:
        box = reader.header().box()
    finally:
        reader.close()
    if box.valid():
        w, s, e, n = box.bottom_left.lon, box.bottom_left.lat, box.top_right.lon, box.top_right.lat
    else:  # no header box: scan the node locations
        w = s = 180.0
        e = n = -180.0
        for node in osmium.FileProcessor(str(pbf), osmium.osm.NODE):
            if node.location.valid():
                lon, lat = node.location.lon, node.location.lat
                w, e, s, n = min(w, lon), max(e, lon), min(s, lat), max(n, lat)
        if w > e:
            raise SetupError("finalize: no .poly boundary and the extract has no nodes")
    return [[(w, s), (e, s), (e, n), (w, n), (w, s)]]


HUB_UID = 10001  # the hub container's user (hub/Dockerfile)
# The pack signing key's public half, mounted by docker-compose.yml (bundle/hub-only/pack-public-key.json).
PACK_KEY = Path("/pack-public-key.json")


def _pack_key(path: Path = PACK_KEY) -> dict | None:
    try:
        return json.loads(path.read_text())
    except (OSError, ValueError):
        return None


def stage_finalize(cfg, data: Path) -> None:
    bi = load_or_make_build_info(cfg, data)
    poly = data / "extract.poly"
    rings = parse_poly(poly.read_text()) if poly.exists() else _bounds_rings(data / "extract.osm.pbf")
    coverage = coverage_geojson(rings)
    # hub.toml holds the feed API key: root and the hub's group only.
    _write_private(data / "hub" / "hub.toml", hub_toml(cfg, coverage, bi["version"], bi.get("cameras", False), _pack_key()), HUB_UID)
    if cfg.camera_alerts and not bi.get("cameras", False):
        print("camera_alerts is on, but this map was built without cameras: run ./setup.sh --refresh")
    _write(data / "bundle.env", caddy_env(cfg))
    traffic = data / "valhalla" / "traffic.tar"
    # The hub (non-root) writes live speeds into this file in place.
    if traffic.exists() and os.geteuid() == 0:
        os.chown(traffic, HUB_UID, HUB_UID)
        traffic.chmod(0o644)


def stage_www(cfg, data: Path, template: Path) -> None:
    from .www import AssetsError
    from .www import stage_www as run

    try:
        run(cfg, data, template)
    except AssetsError as e:
        raise SetupError(f"www: {e}") from None


class SetupError(Exception):
    """A stage failed in a way the host should read about."""


STAGES = {
    "prepare": stage_prepare,
    "download": stage_download,
    "routing": stage_routing,
    "www": stage_www,
    "finalize": stage_finalize,
    "swap": None,  # needs no config: see main()
}


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(prog="privatenav_setup")
    p.add_argument("stage", choices=sorted(STAGES))
    p.add_argument("--config", type=Path, default=Path("/config.toml"))
    p.add_argument("--data", type=Path, default=Path("/data"))
    p.add_argument("--template", type=Path, default=Path("/www-template/style.json"))
    args = p.parse_args(argv)
    if args.stage == "swap":
        from .swap import SwapError, swap

        try:
            result = swap(args.data)
        except SwapError as e:
            print(f"swap: {e}", file=sys.stderr)
            return 1
        print("new build swapped in" + (" (finished an interrupted swap)" if result == "resumed" else ""))
        return 0
    try:
        cfg = load_bundle_config(args.config)
    except ConfigError as e:
        print(f"private-nav.toml: {e}", file=sys.stderr)
        return 2
    try:
        if args.stage == "www":
            stage_www(cfg, args.data, args.template)
        else:
            STAGES[args.stage](cfg, args.data)
    except SetupError as e:
        print(str(e), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
