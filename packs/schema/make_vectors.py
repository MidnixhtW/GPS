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


def micro(v: float) -> int:
    """The coordinate as integer microdegrees, n = round(v * 1e6): the integers polyline6 stores. The input is a
    microdegree value (Valhalla's n * 1e-6, a polyline6 decoder's n / 1e6), so it is never a half-way case."""
    return round(v * 1_000_000)


def _coord(v: float) -> str:
    """n / 1e6 written from the integer with exactly 6 decimals, no rounding and no float formatting: 33750055 →
    "33.750055", -1 → "-0.000001", 0 (including -0.0) → "0.000000". Kotlin: BigDecimal.valueOf(n, 6).toPlainString()."""
    n = micro(v)
    sign = "-" if n < 0 else ""
    n = abs(n)
    return f"{sign}{n // 1_000_000}.{n % 1_000_000:06d}"


def _point(p) -> str:
    lon, lat = p
    return f"{_coord(lat)},{_coord(lon)}"


def key_text(way_id: int, shape) -> str:
    """"pn-seg-v1|{way_id}|{lat0},{lon0}|{lat1},{lon1}|{latN},{lonN}": the first, second and last point (a two-point
    shape repeats its last point), each coordinate as _coord writes it."""
    if len(shape) < 2:
        raise ValueError("a segment shape needs at least 2 points")
    return "|".join([PREFIX, str(int(way_id)), _point(shape[0]), _point(shape[1]), _point(shape[-1])])


def reference_key(way_id: int, shape) -> str:
    """Key of one directed edge: shape is [[lon, lat], ...] in travel direction, at least 2 points.
    hex(sha256(key_text))[0:16]. Duplicate keys within one build get "|n" appended to the text by the builder,
    which is not part of this function."""
    return hashlib.sha256(key_text(way_id, shape).encode("ascii")).hexdigest()[:16]


LOOP = [[-84.39000, 33.75000], [-84.38900, 33.75100], [-84.38800, 33.75000], [-84.39000, 33.75000]]

CASES = [
    {"note": "two-point shape (last point repeated)", "way_id": 4242, "shape": [[-84.388, 33.749], [-84.387, 33.7495]]},
    {"note": "three-point shape", "way_id": 19570471, "shape": [[-84.3880, 33.7490], [-84.3875, 33.7493], [-84.3870, 33.7495]]},
    {"note": "negative zero, and a tiny negative under half a microdegree (the integer 0)", "way_id": 7, "shape": [[-0.0, 0.0], [-0.0000001, 0.5], [1.0, -0.0]]},
    {"note": "one microdegree below zero", "way_id": 8, "shape": [[-0.000001, 0.000001], [0.0, 0.5], [1.0, 2.0]]},
    {"note": "loop, one direction", "way_id": 555, "shape": LOOP},
    {"note": "same loop, other direction (key differs)", "way_id": 555, "shape": list(reversed(LOOP))},
    {"note": "6th-decimal tie values (33750055 * 1e-6 = 33.750054999999996 but 33750055 / 1e6 = 33.750055: both are the integer 33750055)", "way_id": 1001,
     "shape": [[-84.390005, 33.750055], [-84.389995, 33.750065], [-84.999995, 33.999995]]},
    {"note": "a value off the microdegree grid is first rounded to it (-84.1234551 → -84123455)", "way_id": 1002,
     "shape": [[-84.1234551, 33.0000049], [-84.123455, 33.000005], [-84.0, 33.0]]},
    {"note": "large way id", "way_id": 13000000000, "shape": [[-81.09, 32.08], [-81.08, 32.081], [-81.07, 32.082]]},
]


def segment_vectors() -> list[dict]:
    return [{"note": c["note"], "way_id": c["way_id"], "shape": c["shape"], "text": key_text(c["way_id"], c["shape"]),
             "key": reference_key(c["way_id"], c["shape"])} for c in CASES]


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
    ap.add_argument("--segments", action="store_true", help="with --write: only segment-key-vectors.json")
    args = ap.parse_args()
    if not args.write:
        print(json.dumps(segment_vectors(), indent=1))
        return
    _dump(HERE / "segment-key-vectors.json", segment_vectors())
    if args.segments:
        print("wrote segment-key-vectors.json")
        return
    _dump(HERE / "signature-vector.json", signature_vector())
    print("wrote segment-key-vectors.json and signature-vector.json")


if __name__ == "__main__":
    main()
