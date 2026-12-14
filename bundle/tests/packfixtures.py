"""Helpers shared by the pack pipeline tests."""

from __future__ import annotations

import hashlib
import zipfile
from pathlib import Path

from privatenav_setup import www

RANGES = ["0-255", "256-511", "512-767", "768-1023", "1024-1279", "8192-8447", "65280-65535"]


def mini_assets_zip(path: Path) -> str:
    """A small stand-in for the pinned protomaps/basemaps-assets zip (the real one is fetched only in CI), laid out
    the same way. Returns the tree checksum of the files the pipeline keeps, as www.tree_sha256 computes it."""
    top = f"basemaps-assets-{www.ASSETS_COMMIT}/"
    files: dict[str, bytes] = {"fonts/OFL.txt": b"SIL Open Font License (test stand-in)\n"}
    for stack in (*www.FONT_DIRS, "Noto Sans Bold"):
        for r in RANGES:
            files[f"fonts/{stack}/{r}.pbf"] = hashlib.sha256(f"{stack}/{r}".encode()).digest() * 4
    for name in ("light", "dark"):
        for suffix in ("", "@2x"):
            files[f"sprites/v4/{name}{suffix}.json"] = b'{"x": {"x": 0, "y": 0, "width": 1, "height": 1, "pixelRatio": 1}}'
            files[f"sprites/v4/{name}{suffix}.png"] = b"\x89PNG\r\n\x1a\n" + name.encode()
    files["README.md"] = b"not kept\n"
    with zipfile.ZipFile(path, "w") as z:
        for rel, body in sorted(files.items()):
            z.writestr(top + rel, body)
    h = hashlib.sha256()
    kept = sorted((rel, hashlib.sha256(b).hexdigest()) for rel, b in files.items() if www._wanted(rel))
    for rel, digest in kept:
        h.update(f"{rel}\0{digest}\n".encode())
    return h.hexdigest()


def build_fixture_pack(out: Path, work: Path, version: str = "2026-12-14", built_at: str = "2026-12-14T04:00:00Z",
                       extra: list[str] | None = None) -> Path:
    """Runs the pack CLI on fixtures/pack-fixture.toml with stub tiles and the stand-in assets; returns manifest.json."""
    import subprocess
    import sys

    from conftest import FIX

    work.mkdir(parents=True, exist_ok=True)
    zpath = work.parent / f"{work.name}-assets.zip"
    tree = mini_assets_zip(zpath)
    subprocess.run(
        [sys.executable, "-m", "privatenav_setup.pack", "build", "--definition", str(FIX / "pack-fixture.toml"),
         "--out", str(out), "--work", str(work), "--tiles-stub", "--version", version, "--built-at", built_at,
         "--commit", "0123456789abcdef0123456789abcdef01234567", "--assets-zip", str(zpath),
         "--assets-tree-sha256", tree, *(extra or [])],
        check=True,
    )
    return out / "manifest.json"


def sign_with_runtime_key(manifest: Path, key_id: str = "fixture-test", label: str = "Fixture pack test key") -> dict:
    """Signs manifest.json (spec §7.2: writes manifest.json.sig) with a key made here and dropped; returns the public
    key as the app's test-key.json holds it. Only the public half outlives this call."""
    import base64
    import json

    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

    key = Ed25519PrivateKey.generate()
    sig = base64.b64encode(key.sign(manifest.read_bytes())).decode()
    Path(str(manifest) + ".sig").write_text(json.dumps({"alg": "ed25519", "key_id": key_id, "sig": sig}) + "\n")
    pub = base64.b64encode(key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)).decode()
    del key
    return {"key_id": key_id, "public_key": pub, "label": label}
