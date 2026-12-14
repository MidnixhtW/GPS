"""Map style, fonts and sprites served under /tiles/."""

from __future__ import annotations

import hashlib
import os
import shutil
import tempfile
import urllib.request
import zipfile
from pathlib import Path, PurePosixPath

from .config import BundleConfig

# protomaps/basemaps-assets, pinned commit (2025-10-31).
ASSETS_COMMIT = "028c18f713baecad011301ff7a69acc39bcc2ae7"
ASSETS_URL = f"https://github.com/protomaps/basemaps-assets/archive/{ASSETS_COMMIT}.zip"
# GitHub archive zips are not byte-for-byte stable, so the check is over the
# extracted files: sha256 of sorted "<path>\0<sha256 of file>\n" lines for
# every file kept (see tree_sha256). Computed from a clone at ASSETS_COMMIT.
ASSETS_TREE_SHA256 = "7fb5f9875767d60dfe1b875983af36638461abaccb91ff87552045ae3d20c691"
# Only what the committed style uses (plus the font license).
FONT_DIRS = ("Noto Sans Regular", "Noto Sans Medium", "Noto Sans Italic")
KEEP = tuple(f"fonts/{d}/" for d in FONT_DIRS) + ("sprites/v4/",)
KEEP_FILES = ("fonts/OFL.txt",)


class AssetsError(Exception):
    pass


def fill_style(template: str, cfg: BundleConfig) -> str:
    base = f"https://{cfg.domain}/tiles"
    return template.replace("{TILES_URL}", f"pmtiles://{base}/{cfg.state}.pmtiles").replace(
        "{ASSETS_URL}", base
    )


def tree_sha256(root: Path) -> str:
    entries = []
    for p in sorted(root.rglob("*")):
        if p.is_file() and not p.is_symlink():
            rel = p.relative_to(root).as_posix()
            entries.append((rel, hashlib.sha256(p.read_bytes()).hexdigest()))
    h = hashlib.sha256()
    for rel, digest in sorted(entries):
        h.update(f"{rel}\0{digest}\n".encode())
    return h.hexdigest()


def _wanted(rel: str) -> bool:
    return rel in KEEP_FILES or rel.startswith(KEEP)


def extract_assets(zip_path: Path, dest: Path, expected: str | None = None) -> None:
    """Unpack the fonts and sprites we serve into `dest` (fonts/, sprites/v4/),
    checking the tree checksum (the pinned one unless `expected` is given)
    before anything is moved into place."""
    expected = expected or ASSETS_TREE_SHA256
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        stage = Path(tmp)
        with zipfile.ZipFile(zip_path) as z:
            for info in z.infolist():
                parts = PurePosixPath(info.filename).parts
                if info.is_dir() or len(parts) < 2:
                    continue
                rel = PurePosixPath(*parts[1:])  # drop the archive's top folder
                if ".." in rel.parts or rel.is_absolute() or not _wanted(rel.as_posix()):
                    continue
                if (info.external_attr >> 16) & 0o170000 == 0o120000:
                    continue  # symlink entry: never needed for the kept files
                out = stage / rel
                out.parent.mkdir(parents=True, exist_ok=True)
                out.write_bytes(z.read(info))
        got = tree_sha256(stage)
        if got != expected:
            raise AssetsError(f"fonts/sprites checksum {got} does not match the pinned {expected}")
        for top in ("fonts", "sprites"):
            if (dest / top).exists():
                shutil.rmtree(dest / top)
            (stage / top).rename(dest / top)


def stage_www(cfg: BundleConfig, data: Path, template: Path) -> None:
    tiles = data / "www" / "tiles"
    tiles.mkdir(parents=True, exist_ok=True)
    zip_path = os.environ.get("ASSETS_ZIP")
    if zip_path:
        extract_assets(Path(zip_path), tiles)
    else:
        with tempfile.TemporaryDirectory(dir=data) as tmp:
            dl = Path(tmp) / "assets.zip"
            req = urllib.request.Request(ASSETS_URL, headers={"User-Agent": "private-nav-setup"})
            with urllib.request.urlopen(req, timeout=120) as r, open(dl, "wb") as f:
                shutil.copyfileobj(r, f)
            extract_assets(dl, tiles)
    out = tiles / "style.json"
    tmp_out = out.with_name("style.json.tmp")
    tmp_out.write_text(fill_style(Path(template).read_text(), cfg))
    tmp_out.replace(out)
