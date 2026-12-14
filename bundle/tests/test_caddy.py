"""Caddy with the bundle's Caddyfile (plain HTTP) in front of fake upstreams."""

import json
import os
import socket
import struct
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


BIG_CHUNK = b"x" * 65536


def upstream(name):
    class H(BaseHTTPRequestHandler):
        def do_GET(self):
            if "stream=big" in self.path or "33.7492" in self.path or "AbortPlace" in self.path:
                # A large, slow body, so a client can hang up mid-response.
                self.send_response(200)
                self.send_header("content-type", "application/octet-stream")
                self.send_header("content-length", str(len(BIG_CHUNK) * 400))
                self.end_headers()
                try:
                    for _ in range(400):
                        self.wfile.write(BIG_CHUNK)
                        time.sleep(0.005)
                except OSError:
                    pass
                return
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
    def __init__(self, tmp: Path, env: dict, config: Path = BUNDLE / "caddy/Caddyfile"):
        self.out = tmp / "caddy.out"
        self.port = int(env["PORT"])
        self.proc = subprocess.Popen(
            [str(fetch("caddy")), "run", "--config", str(config), "--adapter", "caddyfile"],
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
    places = www / "places/sample-1/12/1087"
    places.mkdir(parents=True)
    (places / "1639.json").write_text('{"places": "plain"}')
    (places / "1639.json.gz").write_bytes(gzip.compress(b'{"places": "gzipped"}'))
    (tmp_path / "secret.txt").write_text("outside the web root")
    mirror = tmp_path / "pack-mirror/packs"
    mirror.mkdir(parents=True)
    (mirror / "catalog.json").write_text('{"format": 1}')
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
        "PACKS_ROOT": str(tmp_path / "pack-mirror"),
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


def test_pack_mirror_served(caddy):
    """The optional pack mirror (spec §7.1) is static files under /packs/; nothing outside it is reachable."""
    assert json.loads(caddy.get("/packs/packs/catalog.json").body) == {"format": 1}
    assert caddy.get("/packs/../secret.txt").status == 404
    assert caddy.get("/packs/%2e%2e/secret.txt").status == 404
    assert caddy.get("/packs/nope.json").status == 404


def test_places_served_precompressed(caddy):
    r = caddy.get("/places/sample-1/12/1087/1639.json", headers={"Accept-Encoding": "gzip"})
    assert r.status == 200 and r.headers.get("Content-Encoding") == "gzip"
    assert json.loads(caddy.get("/places/sample-1/12/1087/1639.json").body) == {"places": "plain"}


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


def abort_mid_body(port: int, path: str) -> None:
    """Request `path`, read part of the body, then reset the connection, as a
    phone does when it loses signal or cancels a stale search."""
    s = socket.create_connection(("127.0.0.1", port), timeout=10)
    s.sendall(f"GET {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Forwarded-For: 198.51.100.23\r\n\r\n".encode())
    got = 0
    while got < 200_000:
        chunk = s.recv(65536)
        assert chunk, "connection closed before the body"
        got += len(chunk)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
    s.close()


def test_client_abort_logs_nothing(caddy):
    """Caddy's reverse proxy logs "aborting with incomplete response" with the
    client address and full URI when a client hangs up mid-body, unless its
    handler logs are excluded."""
    abort_mid_body(caddy.port, "/routing/route?json=%7B%22lat%22%3A33.7492%7D")
    abort_mid_body(caddy.port, "/search/api?q=AbortPlace")
    abort_mid_body(caddy.port, "/v1/reports?tile=12/1/1&stream=big")
    time.sleep(1.5)  # let the upstream copies notice the broken client
    out = caddy.stop_and_read_output()
    assert "server running" in out, out  # start-up messages are still kept
    for needle in ("33.7492", "AbortPlace", "stream=big", "/routing", "/search", "/v1/",
                   "remote_ip", "client_ip", "198.51.100.23", "127.0.0.1:", "uri"):
        assert needle not in out, f"{needle!r} in caddy output:\n{out}"


def test_caddyfile_excludes_request_loggers():
    """Every Caddy logger whose entries carry a client address or URI is off."""
    text = (BUNDLE / "caddy/Caddyfile").read_text()
    line = next(l.split() for l in text.splitlines() if l.strip().startswith("exclude "))
    assert {"http.log.error", "http.handlers", "http.stdlib"} <= set(line[1:])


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
