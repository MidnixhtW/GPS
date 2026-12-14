"""Shared fixtures for the server bundle tests."""

from pathlib import Path

import osmium
import pytest

TESTS = Path(__file__).resolve().parent
FIX = TESTS / "fixtures"
BUNDLE = TESTS.parent
REPO = BUNDLE.parent
HUB = REPO / "hub"

OSM_TIMESTAMP = "2026-12-13T21:00:00Z"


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
