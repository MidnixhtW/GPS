"""Caddy with the bundle's Caddyfile (plain HTTP) in front of fake upstreams."""

import json
import os
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest

from conftest import BUNDLE
from downloads import fetch


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def upstream(name):
    class H(BaseHTTPRequestHandler):
        def do_GET(self):
            body = json.dumps({"upstream": name, "path": self.path, "headers": dict(self.headers)}).encode()
            self.send_response(200)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        do_POST = do_GET

        def log_message(self, *a):
            pass

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


@dataclass
class Resp:
    status: int
    body: bytes
    headers: dict

    @property
    def upstream(self):
        return json.loads(self.body)["upstream"]

    @property
    def path(self):
        return json.loads(self.body)["path"]


class Caddy:
    def __init__(self, tmp: Path, env: dict):
        self.out = tmp / "caddy.out"
        self.port = env["PORT"]
        self.proc = subprocess.Popen(
            [str(fetch("caddy")), "run", "--config", str(BUNDLE / "caddy/Caddyfile"), "--adapter", "caddyfile"],
            env=env, stdout=open(self.out, "w"), stderr=subprocess.STDOUT,
        )
        end = time.time() + 15
        while time.time() < end:
            try:
                socket.create_connection(("127.0.0.1", self.port), timeout=0.5).close()
                return
            except OSError:
                time.sleep(0.1)
        raise AssertionError("caddy did not start: " + self.out.read_text())

    def get(self, path, headers=None, method="GET"):
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", headers=headers or {}, method=method)
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return Resp(r.status, r.read(), dict(r.headers))
        except urllib.error.HTTPError as e:
            return Resp(e.code, e.read(), dict(e.headers))

    def stop_and_read_output(self) -> str:
        self.proc.terminate()
        self.proc.wait(timeout=10)
        return self.out.read_text()


@pytest.fixture
def caddy(tmp_path):
    ups = {n: upstream(n) for n in ("hub", "router", "photon")}
    www = tmp_path / "www"
    (www / "tiles").mkdir(parents=True)
    (www / "tiles/sample.pmtiles").write_bytes(os.urandom(4096))
    (www / "tiles/style.json").write_text('{"version": 8}')
    seg = www / "segments/sample-1/12/1087"
    seg.mkdir(parents=True)
    (seg / "1639.json").write_text('{"plain": true}')
    import gzip
    (seg / "1639.json.gz").write_bytes(gzip.compress(b'{"gzipped": true}'))
    (tmp_path / "secret.txt").write_text("outside the web root")
    port = free_port()
    env = {
        "PATH": os.environ["PATH"],
        "HOME": str(tmp_path),
        "XDG_DATA_HOME": str(tmp_path / "xdg-data"),
        "XDG_CONFIG_HOME": str(tmp_path / "xdg-config"),
        "SITE_ADDRESS": f"http://127.0.0.1:{port}",
        "HUB_UPSTREAM": f"127.0.0.1:{ups['hub'].server_port}",
        "ROUTER_UPSTREAM": f"127.0.0.1:{ups['router'].server_port}",
        "PHOTON_UPSTREAM": f"127.0.0.1:{ups['photon'].server_port}",
        "WWW_ROOT": str(www),
        "PORT": port,
    }
    env = {k: str(v) for k, v in env.items()}
    c = Caddy(tmp_path, env | {"PORT": str(port)})
    c.port = port
    c.upstreams = ups
    yield c
    if c.proc.poll() is None:
        c.stop_and_read_output()
    for u in ups.values():
        u.shutdown()


def test_routes(caddy):
    get = caddy.get
    assert get("/.well-known/private-nav").upstream == "hub"
    for p in ("/v1/reports?tile=12/1/1", "/status", "/status.json"):
        assert get(p).upstream == "hub", p
    r = get("/routing/route?json=%7B%7D")
    assert r.upstream == "router" and r.path == "/route?json=%7B%7D"
    r = get("/search/api?q=Peachtree")
    assert r.upstream == "photon" and r.path == "/api?q=Peachtree"
    assert get("/search/reverse?lat=33.75&lon=-84.39").path == "/reverse?lat=33.75&lon=-84.39"
    assert get("/routing/status").status == 404
    assert get("/routing/tile?json=%7B%7D").status == 404
    assert get("/routing/locate?json=%7B%7D").status == 404
    assert get("/search/apifoo").status == 404
    assert get("/tiles/../Caddyfile").status == 404
    assert get("/tiles/%2e%2e/secret.txt").status == 404
    assert get("/segments/../../secret.txt").status == 404
    assert get("/").status == 404 and get("/nope").status == 404
    rr = get("/tiles/sample.pmtiles", headers={"Range": "bytes=0-99"})
    assert rr.status == 206 and len(rr.body) == 100
    assert json.loads(get("/tiles/style.json").body) == {"version": 8}


def test_segments_precompressed(caddy):
    import gzip

    r = caddy.get("/segments/sample-1/12/1087/1639.json", headers={"Accept-Encoding": "gzip"})
    assert r.status == 200 and r.headers.get("Content-Encoding") == "gzip"
    assert json.loads(gzip.decompress(r.body)) == {"gzipped": True}
    assert json.loads(caddy.get("/segments/sample-1/12/1087/1639.json").body) == {"plain": True}


def test_forwarded_for_reaches_hub(caddy):
    r = caddy.get("/v1/reports?tile=12/1/1")
    assert json.loads(r.body)["headers"]["X-Forwarded-For"].endswith("127.0.0.1")


def test_caddy_logs_nothing_about_requests(caddy):
    caddy.get("/search/api?q=SecretPlace")
    caddy.get("/routing/route?json=%7B%22lat%22%3A33.7491%7D")
    caddy.get("/nope")
    # an upstream that is down makes Caddy log an error unless told not to
    caddy.upstreams["photon"].shutdown()
    caddy.upstreams["photon"].server_close()
    assert caddy.get("/search/api?q=DownPlace").status == 502
    out = caddy.stop_and_read_output()
    for needle in ("SecretPlace", "DownPlace", "33.7491", "/routing", "/search", "/nope", "remote_ip", "client_ip", "127.0.0.1:"):
        assert needle not in out, f"{needle!r} in caddy output:\n{out}"


def test_router_wrapper_is_silent(tmp_path, sample_pbf):
    """router/entrypoint.sh discards everything valhalla_service prints
    (it logs request URLs with coordinates)."""
    import shutil
    import sys

    from privatenav_setup.routing import build_routing

    cfg = json.loads(build_routing(sample_pbf, tmp_path / "data").read_text())
    port = free_port()
    cfg["httpd"]["service"].update(
        listen=f"tcp://127.0.0.1:{port}",
        loopback=f"ipc://{tmp_path}/loopback",
        interrupt=f"ipc://{tmp_path}/interrupt",
    )
    (tmp_path / "serve.json").write_text(json.dumps(cfg))
    env = dict(os.environ,
               VALHALLA_SERVICE=shutil.which("valhalla_service", path=str(Path(sys.executable).parent)),
               VALHALLA_CONFIG=str(tmp_path / "serve.json"), ROUTER_THREADS="1")
    p = subprocess.Popen(["sh", str(BUNDLE / "router/entrypoint.sh")], env=env,
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    try:
        end = time.time() + 20
        q = urllib.parse.quote(json.dumps({"locations": [{"lat": 33.75, "lon": -84.39}, {"lat": 33.75, "lon": -84.38}], "costing": "auto"}))
        while True:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/route?json={q}", timeout=5) as r:
                    assert r.status == 200
                    break
            except OSError:
                if time.time() > end:
                    raise
                time.sleep(0.2)
    finally:
        p.terminate()
        out, err = p.communicate(timeout=10)
    assert out == b"" and err == b""
