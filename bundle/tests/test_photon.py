"""Photon 1.3.0 (pinned jar) imports a Nominatim dump and answers search and
reverse queries with the arguments photon/entrypoint.sh uses."""

import json
import shutil
import socket
import subprocess
import time
import urllib.request

import pytest

from conftest import FIX
from downloads import fetch

pytestmark = [pytest.mark.slow, pytest.mark.skipif(shutil.which("java") is None, reason="java not installed")]


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def get(url):
    with urllib.request.urlopen(url, timeout=10) as r:
        return r.status, json.loads(r.read())


def test_import_and_search(tmp_path):
    jar = fetch("photon")
    data = tmp_path / "photon"
    subprocess.run(
        ["java", "-jar", str(jar), "import", "-import-file", str(FIX / "photon-sample.jsonl"),
         "-data-dir", str(data), "-languages", "en", "-country-codes", "us"],
        check=True, capture_output=True,
    )
    port = free_port()
    # Same arguments as photon/entrypoint.sh, on a test port.
    p = subprocess.Popen(
        ["java", "-Xmx512m", "-jar", str(jar), "serve", "-data-dir", str(data),
         "-listen-ip", "127.0.0.1", "-listen-port", str(port)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    try:
        end = time.time() + 90
        while True:
            try:
                status, body = get(f"http://127.0.0.1:{port}/api?q=Peachtree")
                break
            except OSError:
                if time.time() > end or p.poll() is not None:
                    raise
                time.sleep(0.5)
        assert status == 200
        assert any(f["properties"].get("name") == "Peachtree Street" for f in body["features"]), body
        status, _ = get(f"http://127.0.0.1:{port}/reverse?lat=33.75&lon=-84.39")
        assert status == 200
    finally:
        p.terminate()
        p.wait(timeout=30)
