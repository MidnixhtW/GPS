#!/usr/bin/env python3
"""Shared cross-language test vectors for Private Nav packs (spec §5, §7.2).

    python3 packs/schema/make_vectors.py --write

writes segment-key-vectors.json and signature-vector.json next to this file. The signature vector is
made with a fresh Ed25519 key that exists only in memory: only its public half is written, and the
private key is thrown away when the script exits. Needs the `cryptography` package for --write only.

`reference_key` is the reference implementation of the stable segment key. The pipeline's
`segment_index.segment_key` and the app's `SegmentKey.kt` must agree with it on every vector.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
PREFIX = "pn-seg-v1"


def _coord(v: float) -> str:
    """Rounded to 5 decimals, half-even on the exact binary value (Python's correctly rounded '%.5f').

    Kotlin must match with BigDecimal(v).setScale(5, RoundingMode.HALF_EVEN), not String.format (which
    rounds the shortest decimal form half-up and differs on values such as 33.999995). A negative zero,
    including a tiny negative that rounds to zero, is written as 0.00000.
    """
    s = f"{v:.5f}"
    return "0.00000" if s == "-0.00000" else s


def _point(p) -> str:
    lon, lat = p
    return f"{_coord(lat)},{_coord(lon)}"


def reference_key(way_id: int, shape) -> str:
    """Key of one directed edge: shape is [[lon, lat], ...] in travel direction, at least 2 points.

    hex(sha256("pn-seg-v1|{way_id}|{lat0},{lon0}|{lat1},{lon1}|{latN},{lonN}"))[0:16]: the first,
    second and last point (a two-point shape repeats its last point). Duplicate keys within one build
    get "|n" appended by the builder, which is not part of this function.
    """
    if len(shape) < 2:
        raise ValueError("a segment shape needs at least 2 points")
    text = "|".join([PREFIX, str(int(way_id)), _point(shape[0]), _point(shape[1]), _point(shape[-1])])
    return hashlib.sha256(text.encode("ascii")).hexdigest()[:16]


LOOP = [[-84.39000, 33.75000], [-84.38900, 33.75100], [-84.38800, 33.75000], [-84.39000, 33.75000]]

CASES = [
    {"note": "two-point shape (last point repeated)", "way_id": 4242, "shape": [[-84.388, 33.749], [-84.387, 33.7495]]},
    {"note": "three-point shape", "way_id": 19570471, "shape": [[-84.3880, 33.7490], [-84.3875, 33.7493], [-84.3870, 33.7495]]},
    {"note": "negative zero and a tiny negative that rounds to zero", "way_id": 7, "shape": [[-0.0, 0.0], [-0.000001, 0.5], [1.0, -0.0]]},
    {"note": "loop, one direction", "way_id": 555, "shape": LOOP},
    {"note": "same loop, other direction (key differs)", "way_id": 555, "shape": list(reversed(LOOP))},
    {"note": "coordinates that round at the 6th decimal (-84.999995 is just below a half in binary: -84.99999, not -85.00000)", "way_id": 1001,
     "shape": [[-84.123455, 33.000005], [-84.1234551, 33.0000049], [-84.999995, 33.999995]]},
    {"note": "large way id", "way_id": 13000000000, "shape": [[-81.09, 32.08], [-81.08, 32.081], [-81.07, 32.082]]},
]


def segment_vectors() -> list[dict]:
    return [{"note": c["note"], "way_id": c["way_id"], "shape": c["shape"], "key": reference_key(c["way_id"], c["shape"])} for c in CASES]


SIGNED_MESSAGE = b'{"format": 1, "note": "Private Nav signature test vector"}\n'


def signature_vector() -> dict:
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

    key = Ed25519PrivateKey.generate()  # in memory only; never written anywhere
    sig = key.sign(SIGNED_MESSAGE)
    pub = key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    del key
    return {
        "key_id": "test-vector",
        "public_key": base64.b64encode(pub).decode(),
        "message_b64": base64.b64encode(SIGNED_MESSAGE).decode(),
        "sig_file": {"alg": "ed25519", "key_id": "test-vector", "sig": base64.b64encode(sig).decode()},
    }


def _dump(path: Path, data) -> None:
    path.write_text(json.dumps(data, indent=1) + "\n")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--write", action="store_true", help="write both vector files next to this script")
    args = ap.parse_args()
    if not args.write:
        print(json.dumps(segment_vectors(), indent=1))
        return
    _dump(HERE / "segment-key-vectors.json", segment_vectors())
    _dump(HERE / "signature-vector.json", signature_vector())
    print("wrote segment-key-vectors.json and signature-vector.json")


if __name__ == "__main__":
    main()
