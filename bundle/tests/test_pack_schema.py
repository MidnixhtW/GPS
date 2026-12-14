"""The shared pack schema files and cross-language vectors (packs/schema, spec §5 and §7.2)."""

import base64
import copy
import hashlib
import importlib.util
import json
import sqlite3

import jsonschema
import pytest
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

from conftest import REPO

SCHEMA = REPO / "packs" / "schema"


def _load(name):
    return json.loads((SCHEMA / name).read_text())


def _make_vectors():
    spec = importlib.util.spec_from_file_location("make_vectors", SCHEMA / "make_vectors.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_sql_files_create_cleanly():
    for name in ("data.sql", "search.sql"):
        db = sqlite3.connect(":memory:")
        db.executescript((SCHEMA / name).read_text())
        if name == "search.sql":
            db.execute(
                "INSERT INTO entries(id, name, street, city, kind, category, lat, lon, weight, alt)"
                " VALUES (1, 'Peachtree St NE', NULL, 'Atlanta', 'street', NULL, 33.77, -84.38, 1.0, 'peachtree street northeast')"
            )
            db.execute("INSERT INTO entries_fts(entries_fts) VALUES('rebuild')")
            rows = db.execute("SELECT rowid FROM entries_fts WHERE entries_fts MATCH 'north*'").fetchall()
            assert rows == [(1,)]
        db.close()


def test_signature_vector_verifies():
    v = _load("signature-vector.json")
    assert v["key_id"] == v["sig_file"]["key_id"] == "test-vector"
    assert v["sig_file"]["alg"] == "ed25519"
    pub = base64.b64decode(v["public_key"])
    assert len(pub) == 32
    sig = base64.b64decode(v["sig_file"]["sig"])
    assert len(sig) == 64
    Ed25519PublicKey.from_public_bytes(pub).verify(sig, base64.b64decode(v["message_b64"]))
    assert set(v) == {"key_id", "public_key", "message_b64", "sig_file"}, "only public material is committed"


def test_signature_vector_rejects_flipped_byte():
    v = _load("signature-vector.json")
    key = Ed25519PublicKey.from_public_bytes(base64.b64decode(v["public_key"]))
    msg = bytearray(base64.b64decode(v["message_b64"]))
    msg[0] ^= 0x01
    with pytest.raises(InvalidSignature):
        key.verify(base64.b64decode(v["sig_file"]["sig"]), bytes(msg))


def test_segment_vectors_match_reference():
    mv = _make_vectors()
    vectors = _load("segment-key-vectors.json")
    assert len(vectors) >= 6
    for v in vectors:
        assert len(v["key"]) == 16 and all(c in "0123456789abcdef" for c in v["key"])
        assert mv.reference_key(v["way_id"], v["shape"]) == v["key"], v
    loops = [v["key"] for v in vectors if v["way_id"] == 555]
    assert len(loops) == 2 and loops[0] != loops[1]
    assert any(v["way_id"] > 2**32 for v in vectors)
    # Negative zero is the integer 0.
    assert mv.reference_key(7, [[0.0, 0.0], [0.0, 0.5], [1.0, 0.0]]) == mv.reference_key(7, [[-0.0, -0.0], [-0.0000001, 0.5], [1.0, -0.0]])
    # Every vector states its exact key text, so other languages can check their text before hashing.
    for v in vectors:
        assert mv.key_text(v["way_id"], v["shape"]) == v["text"], v
        assert hashlib.sha256(v["text"].encode("ascii")).hexdigest()[:16] == v["key"]
    # Two-point shape = the last point repeated.
    assert mv.reference_key(1, [[1.0, 2.0], [3.0, 4.0]]) == mv.reference_key(1, [[1.0, 2.0], [3.0, 4.0], [3.0, 4.0]])


def _schema():
    s = _load("manifest.schema.json")
    jsonschema.Draft202012Validator.check_schema(s)
    return jsonschema.Draft202012Validator(s)


def test_manifest_schema_accepts_example():
    v = _schema()
    v.validate(_load("examples/manifest.json"))
    v.validate(_load("examples/catalog.json"))


def test_manifest_schema_rejects_dotdot_name():
    v = _schema()
    for field, bad in (("name", "../evil"), ("name", "valhalla/../../x"), ("name", "/etc/passwd"), ("url", "../other.tar.gz")):
        m = copy.deepcopy(_load("examples/manifest.json"))
        m["files"][0][field] = bad
        with pytest.raises(jsonschema.ValidationError):
            v.validate(m)


def test_segment_key_text_is_integer_microdegrees():
    """pn-seg-v1 hashes each coordinate as the integer n = round(v * 1e6), written n / 1e6 with exactly 6 decimals
    (packs/README.md): the same integers polyline6 stores, so a reader that decodes n / 1e6 and Valhalla's n * 1e-6
    give the same key (P4 review I1)."""
    mv = _make_vectors()
    assert mv.key_text(1, [[-84.39, 33.750055], [0.0, -0.000001], [-0.0, 1.5]]) == \
        "pn-seg-v1|1|33.750055,-84.390000|-0.000001,0.000000|1.500000,0.000000"
    vectors = _load("segment-key-vectors.json")
    ties = [v for v in vectors if "tie" in v["note"]]
    assert ties, "a vector with 6th-decimal ties"
    for v in ties:
        n = [[round(c * 1e6) for c in p] for p in v["shape"]]
        as_valhalla = [[c * 1e-6 for c in p] for p in n]   # how pyvalhalla's get_edge_shape gives them
        as_reader = [[c / 1e6 for c in p] for p in n]      # how a polyline6 decoder gives them
        assert as_valhalla != as_reader, "the vector must contain doubles that differ between the two"
        assert mv.reference_key(v["way_id"], as_valhalla) == mv.reference_key(v["way_id"], as_reader) == v["key"]
