"""Offline signing key tool and the pack release helpers (plan Task 33, spec §9)."""

import base64
import functools
import http.server
import json
import os
import shutil
import subprocess
import tarfile
import threading

import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

from conftest import REPO

TOOLS = REPO / "tools"
SCRIPTS = ["pack-key.sh", "update-catalog.sh", "check-pack-release.sh", "make-pnpack.sh", "mirror-packs.sh"]
needs_openssl3 = pytest.mark.skipif(
    shutil.which("openssl") is None
    or not subprocess.run(["openssl", "version"], capture_output=True, text=True).stdout.startswith("OpenSSL 3"),
    reason="needs OpenSSL 3",
)


def run(*args, env=None, **kw):
    e = {**os.environ, "NO_PROXY": "127.0.0.1,localhost", "no_proxy": "127.0.0.1,localhost", **(env or {})}
    return subprocess.run([str(a) for a in args], env=e, capture_output=True, text=True, **kw)


def test_shellcheck_all_tools():
    assert shutil.which("shellcheck"), "shellcheck missing: pip install -r requirements.txt"
    subprocess.run(["shellcheck", *[str(TOOLS / s) for s in SCRIPTS]], check=True)
    for s in SCRIPTS:
        assert os.access(TOOLS / s, os.X_OK), s


@needs_openssl3
def test_new_refuses_inside_repo():
    keydir = REPO / "bundle" / "tests" / ".cache" / "never-a-key"
    r = run(TOOLS / "pack-key.sh", "new", keydir, env={"PN_KEY_PASS": "x"})
    assert r.returncode == 2 and "git work tree" in r.stderr
    assert not (keydir / "pack-signing-key.pem").exists()


def test_new_refuses_inside_repo_without_git(tmp_path):
    """Review M12: with no working git, a .git folder above the key folder still refuses it."""
    (tmp_path / "repo/.git").mkdir(parents=True)
    fake = tmp_path / "bin"
    fake.mkdir()
    (fake / "git").write_text("#!/bin/sh\nexit 127\n")
    (fake / "git").chmod(0o755)
    keydir = tmp_path / "repo/sub/key"
    r = run(TOOLS / "pack-key.sh", "new", keydir, env={"PN_KEY_PASS": "x", "PATH": f"{fake}:{os.environ['PATH']}"})
    assert r.returncode == 2 and "git work tree" in r.stderr
    assert not keydir.exists()


@needs_openssl3
def test_sign_and_verify_round_trip(tmp_path):
    keydir = tmp_path / "key"
    r = run(TOOLS / "pack-key.sh", "new", keydir, env={"PN_KEY_PASS": "test only"}, check=True)
    pub = json.loads((keydir / "pack-signing-key.pub.json").read_text())
    assert pub["key_id"].startswith("pn-") and len(base64.b64decode(pub["public_key"])) == 32
    assert pub["public_key"] in r.stdout and "PackKeys.kt" in r.stdout and "public_keys" in r.stdout
    # The hub line is the [packs] public_keys form hub/src/config.rs reads (P5 Task 39).
    assert f'public_keys = [{{ key_id = "{pub["key_id"]}", public_key = "{pub["public_key"]}" }}]' in r.stdout
    pem = (keydir / "pack-signing-key.pem").read_text()
    assert "ENCRYPTED PRIVATE KEY" in pem  # passphrase-protected
    assert pem not in r.stdout + r.stderr
    assert (keydir / "pack-signing-key.pem").stat().st_mode & 0o777 == 0o600
    assert run(TOOLS / "pack-key.sh", "new", keydir, env={"PN_KEY_PASS": "x"}).returncode == 2  # never overwrites
    f = tmp_path / "manifest.json"
    f.write_text('{"format": 1}\n')
    assert run(TOOLS / "pack-key.sh", "sign", keydir, f, env={"PN_KEY_PASS": "wrong"}).returncode != 0
    run(TOOLS / "pack-key.sh", "sign", keydir, f, env={"PN_KEY_PASS": "test only"}, check=True)
    sig = json.loads((tmp_path / "manifest.json.sig").read_text())
    assert sig["alg"] == "ed25519" and sig["key_id"] == pub["key_id"] and len(base64.b64decode(sig["sig"])) == 64
    assert run(TOOLS / "pack-key.sh", "verify", keydir / "pack-signing-key.pub.json", f).returncode == 0
    # The app's and the pipeline's verifier accept it too (the same check as cryptography's).
    from privatenav_setup.pack import sign

    assert sign.verify_file(keydir / "pack-signing-key.pub.json", f)


@needs_openssl3
def test_verify_rejects_tampered(tmp_path):
    key = Ed25519PrivateKey.generate()
    pub = tmp_path / "pub.json"
    pub.write_text(json.dumps({"key_id": "pn-t", "public_key": base64.b64encode(
        key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)).decode()}))
    f = tmp_path / "file"
    f.write_bytes(b"pack bytes")
    good = {"alg": "ed25519", "key_id": "pn-t", "sig": base64.b64encode(key.sign(b"pack bytes")).decode()}
    (tmp_path / "file.sig").write_text(json.dumps(good))
    assert run(TOOLS / "pack-key.sh", "verify", pub, f).returncode == 0
    f.write_bytes(b"pack bytez")
    assert run(TOOLS / "pack-key.sh", "verify", pub, f).returncode == 1
    f.write_bytes(b"pack bytes")
    for bad in ({**good, "key_id": "pn-other"}, {**good, "alg": "rsa"}, {**good, "sig": "AAAA"}):
        (tmp_path / "file.sig").write_text(json.dumps(bad))
        assert run(TOOLS / "pack-key.sh", "verify", pub, f).returncode == 1, bad
    (tmp_path / "file.sig").unlink()
    assert run(TOOLS / "pack-key.sh", "verify", pub, f).returncode == 1


def _sign(path, key, key_id="pn-t"):
    (path.parent / (path.name + ".sig")).write_text(
        json.dumps({"alg": "ed25519", "key_id": key_id, "sig": base64.b64encode(key.sign(path.read_bytes())).decode()}))


@pytest.fixture
def served(tmp_path, fixture_pack):
    """A release-like tree over HTTP: packs/catalog.json and pack-fixture-2026-12-14/ with the signed manifest."""
    root = tmp_path / "www"
    rel = root / "pack-fixture-2026-12-14"
    shutil.copytree(fixture_pack, rel)
    key = Ed25519PrivateKey.generate()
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


def test_make_pnpack_order(served, tmp_path):
    root, url = served
    out = tmp_path / "fixture.pnpack"
    r = run(TOOLS / "make-pnpack.sh", f"{url}/pack-fixture-2026-12-14/manifest.json", out)
    assert r.returncode == 0, r.stderr
    manifest = json.loads((root / "pack-fixture-2026-12-14/manifest.json").read_text())
    phone = [f["url"] for f in manifest["files"] if f.get("phone", True)]
    with tarfile.open(out) as t:
        members = t.getmembers()
        assert [m.name for m in members] == ["manifest.json", "manifest.json.sig", *phone]
        assert all(m.isfile() and m.mtime == 0 for m in members)
        assert t.extractfile("manifest.json").read() == (root / "pack-fixture-2026-12-14/manifest.json").read_bytes()
    assert out.read_bytes()[257:263] == b"ustar\x00"
    # A file that doesn't match its manifest is never packed.
    victim = root / "pack-fixture-2026-12-14" / phone[-1]
    victim.write_bytes(victim.read_bytes() + b"x")
    assert run(TOOLS / "make-pnpack.sh", f"{url}/pack-fixture-2026-12-14/manifest.json", tmp_path / "bad.pnpack").returncode != 0
    assert not (tmp_path / "bad.pnpack").exists()


def test_mirror_copies_and_verifies(served, tmp_path):
    root, url = served
    dest = tmp_path / "mirror"
    r = run(TOOLS / "mirror-packs.sh", f"{url}/packs/catalog.json", dest)
    assert r.returncode == 0, r.stderr
    got = sorted(p.relative_to(dest).as_posix() for p in dest.rglob("*") if p.is_file())
    want = sorted(p.relative_to(root).as_posix() for p in root.rglob("*") if p.is_file())
    assert got == want
    for rel in want:
        assert (dest / rel).read_bytes() == (root / rel).read_bytes(), rel
    victim = next((root / "pack-fixture-2026-12-14").glob("*search*"))
    victim.write_bytes(b"tampered")
    assert run(TOOLS / "mirror-packs.sh", f"{url}/packs/catalog.json", tmp_path / "m2").returncode == 1


@pytest.fixture
def fake_gh(tmp_path, served):
    """A `gh` that serves `release download <tag> [--pattern p] --dir d` from the served tree."""
    root, _ = served
    gh = tmp_path / "bin" / "gh"
    gh.parent.mkdir()
    gh.write_text(f"""#!/usr/bin/env python3
import shutil, sys
from pathlib import Path
a = sys.argv[1:]
assert a[:2] == ["release", "download"], a
tag, pattern, d = a[2], None, Path(".")
if "--pattern" in a: pattern = a[a.index("--pattern") + 1]
if "--dir" in a: d = Path(a[a.index("--dir") + 1])
src = Path({str(root)!r}) / tag
if not src.is_dir(): sys.exit("release not found")
d.mkdir(parents=True, exist_ok=True)
for f in src.iterdir():
    if pattern is None or f.name == pattern: shutil.copy(f, d / f.name)
""")
    gh.chmod(0o755)
    return {"GH": str(gh)}


def test_update_catalog(served, fake_gh, tmp_path):
    out = tmp_path / "catalog.json"
    r = run(TOOLS / "update-catalog.sh", "pack-fixture-2026-12-14", "--out", out, env=fake_gh)
    assert r.returncode == 0, r.stderr
    c = json.loads(out.read_text())
    assert [p["id"] for p in c["packs"]] == ["fixture"]
    assert c["packs"][0]["manifest"] == "../pack-fixture-2026-12-14/manifest.json"
    assert run(TOOLS / "update-catalog.sh", "not-a-tag", "--out", out, env=fake_gh).returncode == 2


def test_check_pack_release(served, fake_gh):
    root, _ = served
    r = run(TOOLS / "check-pack-release.sh", "pack-fixture-2026-12-14", env=fake_gh)
    assert r.returncode == 0, r.stdout + r.stderr
    victim = next((root / "pack-fixture-2026-12-14").glob("*segments*"))
    victim.write_bytes(b"x")
    r = run(TOOLS / "check-pack-release.sh", "pack-fixture-2026-12-14", env=fake_gh)
    assert r.returncode == 1 and "BAD" in r.stdout


def test_no_private_key_in_repo():
    files = subprocess.run(["git", "-C", str(REPO), "ls-files", "-z"], capture_output=True, check=True).stdout.split(b"\0")
    assert not [f for f in files if f.endswith((b".pem", b".key"))]
    import re

    # A PEM private key block (any kind), not just the words: the plan and this test name the header.
    pem = re.compile(rb"-----BEGIN [A-Z ]*PRIVATE KEY-----\s*[A-Za-z0-9+/=\s]{40,}-----END [A-Z ]*PRIVATE KEY-----")
    checked = 0
    for f in files:
        p = REPO / f.decode()
        if not f or not p.is_file():
            continue
        assert not pem.search(p.read_bytes()), f
        checked += 1
    assert checked > 100
    assert pem.search(b"-----BEGIN " + b"PRIVATE KEY-----\n" + b"A" * 64 + b"\n-----END " + b"PRIVATE KEY-----\n")
