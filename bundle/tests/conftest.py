"""Shared fixtures for the server bundle tests."""

import os
import socket
import subprocess
import sys
from pathlib import Path

import osmium
import pytest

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
