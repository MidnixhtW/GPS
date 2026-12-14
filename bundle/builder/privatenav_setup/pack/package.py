"""Release assets and manifest.json for a built pack (plan Task 32, spec §7.2)."""

from __future__ import annotations

import gzip
import hashlib
import json
import shutil
from pathlib import Path

from ..generate import SOURCE_URL
from .definitions import PackDef

HERE = Path(__file__).resolve().parent
MAX_ASSET = 2 * 1024**3  # every release asset stays under 2 GiB (GitHub's limit)
ATTRIBUTION = "© OpenStreetMap contributors (ODbL). Map style © Protomaps (BSD-3)."

# role, file in the work folder, installed name (manifest "name"), gzip, for the phone
FILES = [
    ("tiles", "tiles.pmtiles", "tiles.pmtiles", False, True),
    ("routing", "data/valhalla/tiles.tar", "valhalla/tiles.tar", True, True),
    ("traffic", "data/valhalla/traffic.tar", "valhalla/traffic.tar", True, True),
    ("admins", "data/valhalla/admins.sqlite", "valhalla/admins.sqlite", True, True),
    ("search", "search.sqlite", "search.sqlite", True, True),
    ("data", "data.sqlite", "data.sqlite", True, True),
    ("style", "style/style.tar", "style.tar", True, True),
    ("hub", "segments.csv", "segments.csv", True, False),
    ("license", "LICENSE-DATA.txt", "LICENSE-DATA.txt", False, True),
]


class PackageError(Exception):
    pass


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _gzip(src: Path, dst: Path) -> None:
    """gzip -9 with no name and mtime 0, so the same input gives the same bytes."""
    tmp = dst.with_name(dst.name + ".tmp")
    with open(src, "rb") as fin, open(tmp, "wb") as raw:
        with gzip.GzipFile(filename="", mode="wb", compresslevel=9, fileobj=raw, mtime=0) as gz:
            shutil.copyfileobj(fin, gz, 1 << 20)
    tmp.replace(dst)


def asset_name(pack_id: str, name: str, gz: bool) -> str:
    """Release asset name: "<id>-<installed name with / as ->", plus .gz when compressed."""
    return f"{pack_id}-{name.replace('/', '-')}" + (".gz" if gz else "")


def _valhalla_version() -> str:
    """The engine that built the routing tiles (pyvalhalla in this process), which the app's 3.9.x check trusts
    (review M6). The pin is in bundle/tests/requirements.txt and generate.VALHALLA_VERSION."""
    import valhalla

    return valhalla.__version__


def write_license(work: Path, pdef: PackDef, version: str, osm_timestamp: str, commit: str) -> Path:
    text = (HERE / "LICENSE-DATA.txt.in").read_text().format(
        name=pdef.name, id=pdef.id, version=version, osm_timestamp=osm_timestamp, commit=commit, repo=SOURCE_URL)
    out = Path(work) / "LICENSE-DATA.txt"
    out.write_text(text)
    return out


def package(work: Path, out: Path, pdef: PackDef, version: str, built_at: str, osm_timestamp: str, commit: str,
            coverage: dict, probe: dict | None) -> Path:
    """Write the release assets and manifest.json into `out` and return the manifest's path. Compressed files are
    gzip -9 (mtime 0); the tiles are already compressed and the license is left readable."""
    work, out = Path(work), Path(out)
    out.mkdir(parents=True, exist_ok=True)
    if not (work / "LICENSE-DATA.txt").exists():
        write_license(work, pdef, version, osm_timestamp, commit)
    files = []
    for role, rel, name, gz, phone in FILES:
        src = work / rel
        if not src.is_file():
            raise PackageError(f"{role}: {src} is missing")
        url = asset_name(pdef.id, name, gz)
        dst = out / url
        if gz:
            _gzip(src, dst)
        else:
            shutil.copyfile(src, dst)
        size = dst.stat().st_size
        if size >= MAX_ASSET:
            raise PackageError(f"{url} is {size} bytes; every release asset must be under 2 GiB")
        f = {"role": role, "name": name, "url": url, "bytes": size, "sha256": _sha256(dst),
             "compression": "gzip" if gz else "none"}
        if gz:
            f["unpacked_bytes"] = src.stat().st_size
            f["unpacked_sha256"] = _sha256(src)
        if not phone:
            f["phone"] = False
        files.append(f)
    manifest = {
        "format": 1, "id": pdef.id, "name": pdef.name, "version": version, "built_at": built_at,
        "osm_timestamp": osm_timestamp, "pipeline_commit": commit, "valhalla_version": _valhalla_version(),
        "coverage": coverage, "routing_area": coverage,
        "features": {"camera_alerts": pdef.camera_alerts},
    }
    if probe is not None:
        manifest["probe"] = probe
    manifest["attribution"] = ATTRIBUTION
    manifest["files"] = files
    path = out / "manifest.json"
    path.write_text(json.dumps(manifest, indent=1, ensure_ascii=False) + "\n")
    return path
