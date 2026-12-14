"""The pack's local map style (plan Task 30, spec §7.5): the bundle's Protomaps template with placeholders the app
fills with file paths, the fonts it needs (Latin ranges only) and the light sprite, as style.tar."""

from __future__ import annotations

import io
import json
import shutil
import tarfile
import tempfile
from pathlib import Path

from .. import www

FONT_RANGES = ("0-255", "256-511", "512-767", "768-1023", "8192-8447")
TILES = "pmtiles://{tiles}"
GLYPHS = "{glyphs}/{fontstack}/{range}.pbf"
SPRITE = "{sprite}"
ATTRIBUTION = "© Protomaps © OpenStreetMap contributors"


def _font_names(node, out: set[str]) -> None:
    if isinstance(node, dict):
        for k, v in node.items():
            if k == "text-font":
                _strings(v, out)
            else:
                _font_names(v, out)
    elif isinstance(node, list):
        for v in node:
            _font_names(v, out)


def _strings(node, out: set[str]) -> None:
    if isinstance(node, str):
        out.add(node)
    elif isinstance(node, list):
        for v in node:
            _strings(v, out)


def pack_style(template: str) -> tuple[dict, set[str]]:
    """The template with pack placeholders, and every string inside a text-font value (font names or expression
    words; only those with a font folder are kept)."""
    s = json.loads(template)
    for src in s.get("sources", {}).values():
        if "url" in src:
            src["url"] = TILES
        if "attribution" in src:
            src["attribution"] = ATTRIBUTION  # the template's links are web URLs; a pack style has none
    s["glyphs"] = GLYPHS
    s["sprite"] = SPRITE
    fonts: set[str] = set()
    _font_names(s.get("layers", []), fonts)
    text = json.dumps(s)
    if "http" in text.lower() or "{ASSETS_URL}" in text or "{TILES_URL}" in text:
        raise ValueError("pack style still has a web URL or a bundle placeholder")
    return s, fonts


def _add(t: tarfile.TarFile, name: str, body: bytes | None) -> None:
    info = tarfile.TarInfo(name)
    info.mtime = 0
    info.uid = info.gid = 0
    info.uname = info.gname = ""
    if body is None:
        info.type = tarfile.DIRTYPE
        info.mode = 0o755
        t.addfile(info)
    else:
        info.size = len(body)
        info.mode = 0o644
        t.addfile(info, io.BytesIO(body))


def write_style(template: Path, assets_zip: Path, out_dir: Path, *, tree_sha256: str | None = None) -> Path:
    """out_dir/style.tar: style.json, fonts/<stack>/<range>.pbf for the template's font stacks and FONT_RANGES,
    fonts/OFL.txt, and sprites/sprite{,@2x}.{json,png} (the template's light sprite). The assets zip is checked
    against the pinned tree checksum (www.extract_assets), or `tree_sha256` when given. Returns the tar's path."""
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    style, wanted = pack_style(Path(template).read_text())
    files: dict[str, bytes] = {"style.json": (json.dumps(style, indent=1, ensure_ascii=False) + "\n").encode()}
    with tempfile.TemporaryDirectory(dir=out_dir) as tmp:
        assets = Path(tmp) / "assets"
        assets.mkdir()
        www.extract_assets(Path(assets_zip), assets, expected=tree_sha256)
        stacks = sorted(d.name for d in (assets / "fonts").iterdir() if d.is_dir() and d.name in wanted)
        if not stacks:
            raise ValueError("none of the template's fonts are in the assets")
        for stack in stacks:
            for r in FONT_RANGES:
                f = assets / "fonts" / stack / f"{r}.pbf"
                if not f.is_file():
                    raise ValueError(f"missing glyphs {stack}/{r}")
                files[f"fonts/{stack}/{r}.pbf"] = f.read_bytes()
        files["fonts/OFL.txt"] = (assets / "fonts" / "OFL.txt").read_bytes()
        for suffix in ("", "@2x"):
            for ext in ("json", "png"):
                files[f"sprites/sprite{suffix}.{ext}"] = (assets / "sprites" / "v4" / f"light{suffix}.{ext}").read_bytes()
        shutil.rmtree(assets)
    dirs = sorted({str(Path(n).parent) for n in files if "/" in n} | {"fonts", "sprites"})
    out = out_dir / "style.tar"
    tmp_out = out.with_name("style.tar.tmp")
    with tarfile.open(tmp_out, "w", format=tarfile.USTAR_FORMAT) as t:
        _add(t, "style.json", files.pop("style.json"))
        for d in dirs:
            _add(t, d, None)
        for name in sorted(files):
            _add(t, name, files[name])
    tmp_out.replace(out)
    return out
