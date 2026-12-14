"""Pinned release downloads used by the tests, cached in tests/.cache/ and
checked against recorded checksums (never trusted unchecked)."""

from __future__ import annotations

import hashlib
import tarfile
import urllib.request
from pathlib import Path

CACHE = Path(__file__).resolve().parent / ".cache"

CADDY_VERSION = "2.11.9"
CADDY_TARBALL = f"caddy_{CADDY_VERSION}_linux_amd64.tar.gz"
CADDY_URL = f"https://github.com/caddyserver/caddy/releases/download/v{CADDY_VERSION}/{CADDY_TARBALL}"
# SHA-512 line for the tarball in the release's caddy_2.11.9_checksums.txt.
CADDY_SHA512 = (
    "0e85544340290a16ce4bfb76fe7d65e9de1bf3a6e67f5ccfff30b30d27ea4c73"
    "e078077b7bf3e58ae60b6b12e44327705287059c775bca5782e8ee85ea7edd75"
)

PHOTON_VERSION = "1.3.0"
PHOTON_JAR = f"photon-{PHOTON_VERSION}.jar"
PHOTON_URL = f"https://github.com/komoot/photon/releases/download/{PHOTON_VERSION}/{PHOTON_JAR}"
# Recorded on first download (2026-12-14); the photon Dockerfile checks the same value.
PHOTON_SHA256 = "a89707c0045e4807b2a1180e132e68e108d998709f48b6c94b98a6e281f571a5"


def _digest(path: Path, algo: str) -> str:
    h = hashlib.new(algo)
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _cached(name: str, url: str, algo: str, expected: str) -> Path:
    CACHE.mkdir(exist_ok=True)
    path = CACHE / name
    if not path.exists() or _digest(path, algo) != expected:
        tmp = path.with_name(name + ".part")
        urllib.request.urlretrieve(url, tmp)
        got = _digest(tmp, algo)
        if got != expected:
            tmp.unlink()
            raise RuntimeError(f"{name}: {algo} {got} does not match the recorded {expected}")
        tmp.replace(path)
    return path


def fetch(name: str) -> Path:
    """Path to a checked download: 'caddy' (the binary) or 'photon' (the jar)."""
    if name == "caddy":
        tarball = _cached(CADDY_TARBALL, CADDY_URL, "sha512", CADDY_SHA512)
        binary = CACHE / f"caddy-{CADDY_VERSION}"
        if not binary.exists():
            with tarfile.open(tarball) as t:
                member = t.extractfile("caddy")
                binary.write_bytes(member.read())
            binary.chmod(0o755)
        return binary
    if name == "photon":
        return _cached(PHOTON_JAR, PHOTON_URL, "sha256", PHOTON_SHA256)
    raise KeyError(name)
