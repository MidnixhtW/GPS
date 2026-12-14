"""Final review Minor 2: version and time ordering, shared with the app and the hub (packs/schema/order-vectors.json)."""

import json
from pathlib import Path

import pytest

from privatenav_setup.pack.catalog import _version_key, is_utc_time, update_catalog

REPO = Path(__file__).resolve().parents[2]
VECTORS = json.loads((REPO / "packs/schema/order-vectors.json").read_text())


def _cmp(a: str, b: str) -> int:
    ka, kb = _version_key(a), _version_key(b)
    return (ka > kb) - (ka < kb)


@pytest.mark.parametrize("v", VECTORS["versions"], ids=lambda v: f"{v['a']}~{v['b']}")
def test_version_order(v):
    assert _cmp(v["a"], v["b"]) == v["cmp"]
    assert _cmp(v["b"], v["a"]) == -v["cmp"]


@pytest.mark.parametrize("t", VECTORS["times_valid"])
def test_valid_times(t):
    assert is_utc_time(t)


@pytest.mark.parametrize("t", VECTORS["times_invalid"])
def test_invalid_times(t):
    assert not is_utc_time(t)


def test_catalog_refuses_a_non_schema_updated_time():
    manifest = {"format": 1, "id": "fixture", "name": "Fixture", "version": "2027-01-02", "files": [],
                "coverage": {"type": "Polygon", "coordinates": [[[0, 0], [1, 0], [1, 1], [0, 0]]]}}
    with pytest.raises(ValueError, match="updated"):
        update_catalog(None, manifest, "m.json", "2027-01-02T05:00:00+00:00")
