"""Map pack pipeline.

    python -m privatenav_setup.pack build --definition <name|path> --out <dir> [--work <dir>] [--tiles-stub]
        [--version YYYY-MM-DD]
    python -m privatenav_setup.pack catalog-update --manifest <file> --manifest-ref <url> --out <file>
        [--catalog <file>] [--updated <timestamp>]
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import urllib.request
from datetime import UTC, datetime
from pathlib import Path

from . import checkout_file
from .definitions import PackDefError, load

TEMPLATE_REL = "bundle/www-template/style.json"


def _now() -> datetime:
    return datetime.now(UTC).replace(microsecond=0)


def _commit() -> str:
    if os.environ.get("GITHUB_SHA"):
        return os.environ["GITHUB_SHA"]
    try:
        return subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True,
                              check=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def _assets_zip(args, work: Path) -> Path:
    from .. import www

    if args.assets_zip:
        return args.assets_zip
    if os.environ.get("ASSETS_ZIP"):
        return Path(os.environ["ASSETS_ZIP"])
    dest = work / "basemaps-assets.zip"
    if not dest.exists():
        req = urllib.request.Request(www.ASSETS_URL, headers={"User-Agent": "private-nav-setup"})
        tmp = dest.with_name(dest.name + ".part")
        with urllib.request.urlopen(req, timeout=300) as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f)
        tmp.replace(dest)
    return dest


def _stage(name: str) -> None:
    print(f"pack: {name}", flush=True)


def build(args) -> int:
    from ..places import extract_places
    from ..routing import build_routing
    from ..segment_index import build_segments, write_csv
    from . import extract
    from .data_db import write_data_db
    from .package import package, write_license
    from .probe import pick_probe
    from .search_index import assign_cities, collect_rows, write_search_db
    from .style import write_style
    from .tiles import build_tiles

    pdef = load(args.definition)
    # Checked before any stage, so a missing template can't fail the style stage after an hour of extract and routing.
    template = args.template or checkout_file(TEMPLATE_REL)
    if template is None or not template.is_file():
        raise PackDefError(f"no map style template ({args.template or TEMPLATE_REL}): run from the repository "
                           f"checkout, or pass --template <path to {TEMPLATE_REL}>")
    args.template = template
    now = _now()
    version = args.pack_version or f"{now:%Y-%m-%d}"
    built_at = args.built_at or now.strftime("%Y-%m-%dT%H:%M:%SZ")
    out = args.out.resolve()
    work = (args.work or out.parent / f"work-{pdef.id}").resolve()
    work.mkdir(parents=True, exist_ok=True)

    _stage("sources")
    sources = extract.download_sources(pdef, work / "sources")
    poly_text = (pdef.poly or work / "sources" / "area-source.poly").read_text()
    area = extract.buffered_area(poly_text, pdef.buffer_km)
    area_poly = work / "area.poly"
    extract.write_poly(area, area_poly)

    _stage("extract")
    pbf = work / "extract.osm.pbf"
    if shutil.which("osmium"):
        extract.merge_and_cut(sources, area_poly, pbf)
    elif pdef.extract is not None:
        print("pack: osmium-tool not found; the local extract is merged without a cut", file=sys.stderr)
        extract.merge_local(sources, pbf)
    else:
        raise extract.ExtractError("osmium-tool is not installed (apt-get install osmium-tool)")
    osm_ts = extract.osm_timestamp([pbf])
    if not osm_ts:
        raise extract.ExtractError("the extract has no data date")

    # Tiles and style first: Planetiler is a separate Java process with its own heap (--tiles-heap), and it runs
    # before routing, data and search fill this process with segments and rows (P4 review M1).
    _stage("tiles" + (" (stub)" if args.tiles_stub else ""))
    build_tiles(pbf, area_poly, work / "tiles.pmtiles", stub=args.tiles_stub, heap=args.tiles_heap)

    _stage("style")
    write_style(args.template, _assets_zip(args, work), work / "style", tree_sha256=args.assets_tree_sha256)

    _stage("routing")
    config = build_routing(pbf, work / "data")
    segments = build_segments(config)
    write_csv(segments, work / "segments.csv", version)

    _stage("data")
    places = extract_places(pbf, cameras=pdef.camera_alerts)
    write_data_db(segments, places, work / "data.sqlite", version)
    del places

    _stage("search")
    rows = collect_rows(pbf)
    assign_cities(rows, pbf)
    write_search_db(rows, work / "search.sqlite", version)
    n_rows = len(rows)
    del rows

    _stage("probe")
    probe = pick_probe(config, segments, relaxed=pdef.extract is not None)

    _stage("package")
    commit = args.commit or _commit()
    write_license(work, pdef, version, osm_ts, commit)
    manifest = package(work, out, pdef, version, built_at, osm_ts, commit, area, probe)
    m = json.loads(manifest.read_text())
    total = sum(f["bytes"] for f in m["files"])
    print(f"pack: {pdef.id} {version}: {len(m['files'])} files, {total} bytes, {len(segments)} segments, "
          f"{n_rows} search rows, probe {'yes' if probe else 'none'} → {manifest}")
    return 0


def catalog_update(args) -> int:
    from .catalog import update_catalog

    catalog = json.loads(args.catalog.read_text()) if args.catalog else None
    manifest = json.loads(args.manifest.read_text())
    updated = args.updated or _now().strftime("%Y-%m-%dT%H:%M:%SZ")
    try:
        result = update_catalog(catalog, manifest, args.manifest_ref, updated, force=args.force)
    except ValueError as e:
        print(f"pack: {e}", file=sys.stderr)
        return 1
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, indent=1, ensure_ascii=False) + "\n")
    print(f"catalog: {len(result['packs'])} packs → {args.out}")
    return 0


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(prog="privatenav_setup.pack", description="Build Private Nav map packs.")
    sub = p.add_subparsers(dest="command", required=True)
    b = sub.add_parser("build", help="build a pack into --out")
    b.add_argument("--definition", required=True, help="definition name (georgia) or path to a .toml")
    b.add_argument("--out", type=Path, required=True, help="where the release assets and manifest.json go")
    b.add_argument("--work", type=Path, help="work folder (default: <out>/../work-<id>)")
    b.add_argument("--tiles-stub", action="store_true", help="write a one-tile PMTiles stub instead of running Planetiler")
    b.add_argument("--tiles-heap", default="3g", help="Planetiler's Java heap (default 3g)")
    b.add_argument("--version", dest="pack_version", help="pack version YYYY-MM-DD[-n] (default: today, UTC)")
    b.add_argument("--built-at", help="build time recorded in the manifest (default: now, UTC)")
    b.add_argument("--commit", help="pipeline commit recorded in the manifest (default: $GITHUB_SHA or git HEAD)")
    b.add_argument("--template", type=Path, help=f"map style template (default: {TEMPLATE_REL} of the checkout)")
    b.add_argument("--assets-zip", type=Path, help="basemaps-assets zip (default: $ASSETS_ZIP or the pinned download)")
    b.add_argument("--assets-tree-sha256", help="expected fonts/sprites tree checksum (default: the pinned one; "
                   "for test assets only)")
    c = sub.add_parser("catalog-update", help="add or replace a pack in a catalog")
    c.add_argument("--catalog", type=Path, help="the current catalog.json (none: start a new one)")
    c.add_argument("--manifest", type=Path, required=True)
    c.add_argument("--manifest-ref", required=True, help="the manifest's URL, relative to the catalog")
    c.add_argument("--updated", help="catalog time (default: now, UTC)")
    c.add_argument("--out", type=Path, required=True)
    c.add_argument("--force", action="store_true", help="allow an older pack version or an updated time not later "
                   "than the current catalog's (the app's anti-rollback may then refuse it)")
    args = p.parse_args(argv)
    try:
        if args.command == "build":
            return build(args)
        return catalog_update(args)
    except PackDefError as e:
        print(f"pack: {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
