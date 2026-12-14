"""Signature checks for pack files (spec §7.2): {"alg": "ed25519", "key_id": ..., "sig": <base64>} over the exact
bytes of the signed file. Only verification lives here; signing is the owner's offline tool (tools/pack-key.sh)."""

from __future__ import annotations

import base64
import json
from pathlib import Path


def verify(public_key_b64: str, key_id: str, data: bytes, sig_file: bytes) -> bool:
    from cryptography.exceptions import InvalidSignature
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

    try:
        sig = json.loads(sig_file)
        if sig.get("alg") != "ed25519" or sig.get("key_id") != key_id:
            return False
        raw = base64.b64decode(sig["sig"], validate=True)
        key = Ed25519PublicKey.from_public_bytes(base64.b64decode(public_key_b64, validate=True))
        key.verify(raw, data)
        return True
    except (InvalidSignature, ValueError, KeyError, TypeError):
        return False


def verify_file(pub_json: Path, file: Path) -> bool:
    """`file` against `file`.sig with the public key file {"key_id", "public_key"} (what pack-key.sh new writes)."""
    pub = json.loads(Path(pub_json).read_text())
    sig = Path(str(file) + ".sig")
    if not sig.is_file():
        return False
    return verify(pub["public_key"], pub["key_id"], Path(file).read_bytes(), sig.read_bytes())
