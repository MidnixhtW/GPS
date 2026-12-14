"""Setup stages: python -m privatenav_setup <stage> --config <toml> --data <dir>."""

from __future__ import annotations

import argparse
import json
import sys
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


def stage_prepare(cfg, data: Path) -> None:
    _write(data / "urls.json", json.dumps(extract_urls(cfg), indent=2) + "\n")
    _write(data / "bundle.env", caddy_env(cfg))


def load_or_make_build_info(cfg, data: Path) -> dict:
    path = data / "build.json"
    if path.exists():
        return json.loads(path.read_text())
    bi = build_info(cfg.state, data / "extract.osm.pbf", datetime.now(UTC))
    _write(path, json.dumps(bi, indent=2) + "\n")
    return bi


def stage_routing(cfg, data: Path) -> None:
    """Routing graph, traffic file, build facts, segment index and tiles."""
    from .routing import build_routing
    from .segment_index import build_segments, write_csv, write_tiles

    config = build_routing(data / "extract.osm.pbf", data)
    bi = build_info(cfg.state, data / "extract.osm.pbf", datetime.now(UTC))
    _write(data / "build.json", json.dumps(bi, indent=2) + "\n")
    segments = build_segments(config)
    write_csv(segments, data / "segments.csv", bi["version"])
    tiles = write_tiles(segments, data / "www", bi["version"])
    print(f"{len(segments)} road segments, {tiles} segment tiles, version {bi['version']}")


def stage_finalize(cfg, data: Path) -> None:
    bi = load_or_make_build_info(cfg, data)
    coverage = coverage_geojson(parse_poly((data / "extract.poly").read_text()))
    _write(data / "hub" / "hub.toml", hub_toml(cfg, coverage, bi["version"]))
    _write(data / "bundle.env", caddy_env(cfg))


STAGES = {"prepare": stage_prepare, "routing": stage_routing, "finalize": stage_finalize}


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(prog="privatenav_setup")
    p.add_argument("stage", choices=sorted(STAGES))
    p.add_argument("--config", type=Path, default=Path("/config.toml"))
    p.add_argument("--data", type=Path, default=Path("/data"))
    args = p.parse_args(argv)
    try:
        cfg = load_bundle_config(args.config)
    except ConfigError as e:
        print(f"private-nav.toml: {e}", file=sys.stderr)
        return 2
    STAGES[args.stage](cfg, args.data)
    return 0


if __name__ == "__main__":
    sys.exit(main())
