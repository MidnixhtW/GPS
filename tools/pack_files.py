#!/usr/bin/env python3
"""Helpers for the pack release tools (standard library only; run with python3 -I).

    pack_files.py urls <manifest.json> [--phone]        asset names (manifest "url"), one per line
    pack_files.py verify <manifest.json> <dir> [--phone] check each asset's size and SHA-256 (and its gzip body)
    pack_files.py pnpack <manifest.json> <dir> <out>    the .pnpack tar: manifest.json, manifest.json.sig, phone files
    pack_files.py catalog-manifests <catalog.json>      manifest URLs, one per line
    pack_files.py mirror-plan <catalog-url> <catalog.json>  where a mirror puts the catalog and each manifest:
        "catalog <path>" then "manifest <url> <path>" lines, paths relative to the mirror's root
"""

from __future__ import annotations

import gzip
import hashlib
import io
import json
import re
import sys
import tarfile
from pathlib import Path

SAFE = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9._-]*(/[A-Za-z0-9_][A-Za-z0-9._-]*)*$")


def _manifest(path: str) -> dict:
    m = json.loads(Path(path).read_text())
    if m.get("format") != 1:
        sys.exit(f"{path}: format {m.get('format')!r} is not 1")
    for f in m["files"]:
        if not SAFE.match(f["url"]) or ".." in f["url"].split("/"):
            sys.exit(f"{path}: unsafe asset name {f['url']!r}")
    return m


def _files(m: dict, phone: bool) -> list[dict]:
    return [f for f in m["files"] if f.get("phone", True) or not phone]


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify(manifest: str, folder: str, phone: bool) -> int:
    bad = 0
    for f in _files(_manifest(manifest), phone):
        p = Path(folder) / f["url"]
        if not p.is_file():
            print(f"MISSING {f['url']}")
            bad += 1
            continue
        if p.stat().st_size != f["bytes"] or _sha256(p) != f["sha256"]:
            print(f"BAD     {f['url']}")
            bad += 1
            continue
        if f.get("compression") == "gzip":
            h, n = hashlib.sha256(), 0
            with gzip.open(p, "rb") as g:
                for chunk in iter(lambda: g.read(1 << 20), b""):
                    h.update(chunk)
                    n += len(chunk)
            if n != f["unpacked_bytes"] or h.hexdigest() != f["unpacked_sha256"]:
                print(f"BAD     {f['url']} (unpacked)")
                bad += 1
                continue
        print(f"ok      {f['url']}")
    return 1 if bad else 0


def _add(t: tarfile.TarFile, name: str, path: Path) -> None:
    info = tarfile.TarInfo(name)
    info.size = path.stat().st_size
    info.mtime = 0
    info.mode = 0o644
    info.uid = info.gid = 0
    info.uname = info.gname = ""
    with open(path, "rb") as fh:
        t.addfile(info, fh)


def pnpack(manifest: str, folder: str, out: str) -> int:
    m = _manifest(manifest)
    d = Path(folder)
    sig = Path(manifest + ".sig")
    if not sig.is_file():
        sys.exit(f"{sig} is missing: a .pnpack needs the signed manifest")
    tmp = Path(out + ".tmp")
    with tarfile.open(tmp, "w", format=tarfile.USTAR_FORMAT) as t:
        _add(t, "manifest.json", Path(manifest))
        _add(t, "manifest.json.sig", sig)
        for f in _files(m, phone=True):
            _add(t, f["url"], d / f["url"])
    tmp.replace(out)
    return 0


def mirror_plan(catalog_url: str, catalog: str) -> int:
    """Paths relative to the deepest folder holding the catalog and every manifest, so relative links still work."""
    from posixpath import dirname, relpath
    from urllib.parse import urljoin, urlsplit

    c = json.loads(Path(catalog).read_text())
    if c.get("format") != 1:
        sys.exit(f"{catalog}: format {c.get('format')!r} is not 1")
    base = urlsplit(catalog_url)
    urls = [urljoin(catalog_url, p["manifest"]) for p in c["packs"]]
    for u in urls:
        s = urlsplit(u)
        if (s.scheme, s.netloc) != (base.scheme, base.netloc):
            sys.exit(f"manifest {u} is on another host; a mirror copies one host only")
    dirs = [dirname(base.path)] + [dirname(urlsplit(u).path) for u in urls]
    root = dirs[0]
    while not all(d == root or d.startswith(root.rstrip("/") + "/") for d in dirs):
        root = dirname(root)
    rel = lambda path: relpath(path, root)  # noqa: E731
    out = [f"catalog {rel(base.path)}"]
    for u in urls:
        path = rel(urlsplit(u).path)
        if ".." in path.split("/") or not SAFE.match(path):
            sys.exit(f"unsafe manifest path {path!r}")
        out.append(f"manifest {u} {path}")
    print("\n".join(out))
    return 0


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        sys.exit(__doc__)
    cmd, args = argv[0], argv[1:]
    phone = "--phone" in args
    args = [a for a in args if a != "--phone"]
    if cmd == "urls":
        print("\n".join(f["url"] for f in _files(_manifest(args[0]), phone)))
        return 0
    if cmd == "verify":
        return verify(args[0], args[1], phone)
    if cmd == "pnpack":
        return pnpack(args[0], args[1], args[2])
    if cmd == "catalog-manifests":
        c = json.loads(Path(args[0]).read_text())
        if c.get("format") != 1:
            sys.exit(f"{args[0]}: format {c.get('format')!r} is not 1")
        print("\n".join(p["manifest"] for p in c["packs"]))
        return 0
    if cmd == "mirror-plan":
        return mirror_plan(args[0], args[1])
    sys.exit(__doc__)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
