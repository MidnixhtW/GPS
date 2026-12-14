"""Shared fixtures for the server bundle tests."""

import base64
import functools
import http.server
import json
import os
import shutil
import socket
import subprocess
import sys
import threading
from pathlib import Path

import osmium
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

TESTS = Path(__file__).resolve().parent
FIX = TESTS / "fixtures"
BUNDLE = TESTS.parent
REPO = BUNDLE.parent
HUB = REPO / "hub"

OSM_TIMESTAMP = "2026-12-13T21:00:00Z"

# pyvalhalla's command-line tools live next to this interpreter.
os.environ["PATH"] = str(Path(sys.executable).parent) + os.pathsep + os.environ.get("PATH", "")


@pytest.fixture(scope="session")
def sample_pbf(tmp_path_factory) -> Path:
    """fixtures/sample.osm as PBF, with a replication timestamp in its header."""
    pbf = tmp_path_factory.mktemp("pbf") / "sample.osm.pbf"
    header = osmium.io.Header()
    header.set("osmosis_replication_timestamp", OSM_TIMESTAMP)
    with osmium.SimpleWriter(str(pbf), header=header) as w:
        for obj in osmium.FileProcessor(str(FIX / "sample.osm")):
            w.add(obj)
    return pbf


@pytest.fixture(scope="session")
def hub_binary() -> Path:
    """The hub, built in release mode."""
    subprocess.run(["cargo", "build", "--release", "-q", "--manifest-path", str(HUB / "Cargo.toml")], check=True)
    return HUB / "target" / "release" / "hub"


@pytest.fixture
def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@pytest.fixture(scope="session")
def fixture_pack(tmp_path_factory) -> Path:
    """The fixture pack built by the pack CLI (stub tiles); returns the folder holding manifest.json and the assets."""
    from packfixtures import build_fixture_pack

    root = tmp_path_factory.mktemp("fixture-pack")
    return build_fixture_pack(root / "dist", root / "work").parent


def _sign(path, key, key_id="pn-t"):
    (path.parent / (path.name + ".sig")).write_text(
        json.dumps({"alg": "ed25519", "key_id": key_id, "sig": base64.b64encode(key.sign(path.read_bytes())).decode()}))


@pytest.fixture
def served(tmp_path, fixture_pack):
    """A release-like tree over HTTP: packs/catalog.json and pack-fixture-2026-12-14/ with the signed manifest.
    The signing key's public half is written outside the served tree, to tmp_path/pack-pub.json (key id pn-t)."""
    root = tmp_path / "www"
    rel = root / "pack-fixture-2026-12-14"
    shutil.copytree(fixture_pack, rel)
    key = Ed25519PrivateKey.generate()
    raw = key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    (tmp_path / "pack-pub.json").write_text(json.dumps({"key_id": "pn-t", "public_key": base64.b64encode(raw).decode()}))
    _sign(rel / "manifest.json", key)
    (root / "packs").mkdir()
    subprocess.run(["python3", "-m", "privatenav_setup.pack", "catalog-update", "--manifest", str(rel / "manifest.json"),
                    "--manifest-ref", "../pack-fixture-2026-12-14/manifest.json", "--updated", "2026-12-14T05:00:00Z",
                    "--out", str(root / "packs/catalog.json")], check=True, env={**os.environ, "PYTHONPATH": str(REPO / "bundle/builder")})
    _sign(root / "packs/catalog.json", key)
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(root))
    handler.log_message = lambda *a: None
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    yield root, f"http://127.0.0.1:{server.server_address[1]}"
    server.shutdown()
