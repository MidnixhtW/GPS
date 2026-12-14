"""End to end: speed reports sent to the hub slow a route served by a
running Valhalla, without restarting it; stopping the hub clears the speeds,
and so does a hub start after a crash."""

import ctypes
import json
import socket
import struct
import subprocess
import time
import urllib.request
from pathlib import Path

import pytest

from privatenav_setup.routing import build_routing
from privatenav_setup.segment_index import build_segments, write_csv

A = (33.75, -84.39)
B = (33.75, -84.38)


class TrafficSpeed(ctypes.LittleEndianStructure):
    """Mirror of valhalla/baldr/traffictile.h TrafficSpeed (low bit first)."""

    _fields_ = [
        ("overall_encoded_speed", ctypes.c_uint64, 7),
        ("encoded_speed1", ctypes.c_uint64, 7),
        ("encoded_speed2", ctypes.c_uint64, 7),
        ("encoded_speed3", ctypes.c_uint64, 7),
        ("breakpoint1", ctypes.c_uint64, 8),
        ("breakpoint2", ctypes.c_uint64, 8),
        ("congestion1", ctypes.c_uint64, 6),
        ("congestion2", ctypes.c_uint64, 6),
        ("congestion3", ctypes.c_uint64, 6),
        ("has_incidents", ctypes.c_uint64, 1),
        ("spare", ctypes.c_uint64, 1),
    ]


def port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def http(method, url, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method, headers={"content-type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def wait_for(url, seconds=20):
    end = time.time() + seconds
    while time.time() < end:
        try:
            if http("GET", url)[0] == 200:
                return
        except OSError:
            pass
        time.sleep(0.2)
    raise AssertionError(f"{url} did not come up")


def traffic_slot(tar: Path, graph_id: int) -> int:
    """Byte offset of an edge's speed word in traffic.tar."""
    level, tile, local = graph_id & 7, (graph_id >> 3) & 0x3FFFFF, (graph_id >> 25) & 0x1FFFFF
    tile_id = tile << 3 | level
    b = tar.read_bytes()
    size = int(b[124:136].strip(b"\0 "), 8)
    for i in range(512, 512 + size, 16):
        offset, tid, _ = struct.unpack_from("<QLL", b, i)
        if tid == tile_id:
            return offset + 32 + 8 * local
    raise KeyError(tile_id)


def traffic_word(tar: Path, graph_id: int) -> int:
    return struct.unpack_from("<Q", tar.read_bytes(), traffic_slot(tar, graph_id))[0]


def set_traffic_word(tar: Path, graph_id: int, word: int) -> None:
    """Write a speed word in place, as a hub that crashed would leave it."""
    at = traffic_slot(tar, graph_id)
    with open(tar, "r+b") as f:
        f.seek(at)
        f.write(struct.pack("<Q", word))


@pytest.fixture(scope="module")
def built(tmp_path_factory, sample_pbf):
    data = tmp_path_factory.mktemp("e2e")
    cfg_path = build_routing(sample_pbf, data)
    segs = build_segments(cfg_path)
    write_csv(segs, data / "segments.csv", "sample-1")
    # Serve on a free port with private IPC sockets.
    cfg = json.loads(cfg_path.read_text())
    vport = port()
    svc = cfg["httpd"]["service"]
    svc["listen"] = f"tcp://127.0.0.1:{vport}"
    svc["loopback"] = f"ipc://{data}/loopback"
    svc["interrupt"] = f"ipc://{data}/interrupt"
    serve = data / "serve.json"
    serve.write_text(json.dumps(cfg))
    return data, serve, segs, vport


class Hub:
    def __init__(self, binary, config):
        self.binary, self.config, self.proc = binary, config, None

    def start(self, url):
        self.proc = subprocess.Popen([str(self.binary), "--config", str(self.config)],
                                     stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        wait_for(url)

    def stop(self):
        self.proc.terminate()
        out = self.proc.communicate(timeout=10)[0].decode()
        return out


def route(vport):
    body = {"locations": [{"lat": A[0], "lon": A[1]}, {"lat": B[0], "lon": B[1]}],
            "costing": "auto", "date_time": {"type": 0}, "units": "kilometers"}
    status, raw = http("POST", f"http://127.0.0.1:{vport}/route", body)
    assert status == 200, raw[:300]
    trip = json.loads(raw)["trip"]
    names = {n for leg in trip["legs"] for m in leg["maneuvers"] for n in m.get("street_names", [])}
    return trip["summary"]["time"], names


def poll(predicate, vport, seconds=10):
    end = time.time() + seconds
    last = None
    while time.time() < end:
        last = route(vport)
        if predicate(*last):
            return last
        time.sleep(0.3)
    raise AssertionError(f"route did not change as expected, last {last}")


def test_reports_slow_the_route_without_restart(built, hub_binary, tmp_path):
    data, serve, segs, vport = built
    valhalla = subprocess.Popen(["valhalla_service", str(serve), "1"],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    hub = None
    try:
        wait_for(f"http://127.0.0.1:{vport}/status")
        eta0, names0 = route(vport)
        assert "South Ave" in names0

        hport = port()
        cfg = tmp_path / "hub.toml"
        cfg.write_text(f"""
name = "E2E"
listen = "127.0.0.1:{hport}"
database = "{tmp_path / 'hub.db'}"
trust_proxy = false
[coverage]
type = "Polygon"
coordinates = [[[-84.40, 33.74], [-84.37, 33.74], [-84.37, 33.77], [-84.40, 33.77], [-84.40, 33.74]]]
[services]
routing = "http://127.0.0.1:{vport}"
tiles = "http://127.0.0.1/tiles"
search = "http://127.0.0.1/search"
[traffic]
segments = "{data / 'segments.csv'}"
file = "{data / 'valhalla/traffic.tar'}"
interval_secs = 1
""")
        hub = Hub(hub_binary, cfg)
        base = f"http://127.0.0.1:{hport}"
        hub.start(f"{base}/status.json")
        status = json.loads(http("GET", f"{base}/status.json")[1])
        assert status["traffic"]["enabled"] is True

        eastbound = [s for s in segs if s.way_id == 100 and s.shape[0][0] < s.shape[-1][0]]
        assert len(eastbound) == 2
        for s in eastbound:
            for _ in range(3):
                code, body = http("POST", f"{base}/v1/speeds", {"way_id": 100, "index": s.index, "speed_kmh": 5})
                assert code == 204, body

        eta, names = poll(lambda eta, names: eta > eta0 * 2 or "South Ave" not in names, vport)
        assert valhalla.poll() is None, "valhalla_service must not have restarted"

        w = TrafficSpeed.from_buffer_copy(struct.pack("<Q", traffic_word(data / "valhalla/traffic.tar", eastbound[0].edge_id)))
        assert w.overall_encoded_speed == 3  # 5 km/h -> round(2.5) = 3
        assert w.encoded_speed1 == 3 and w.breakpoint1 == 255 and w.congestion1 == 0

        tar = data / "valhalla/traffic.tar"
        stale = traffic_word(tar, eastbound[0].edge_id)
        out = hub.stop()  # SIGTERM: a graceful shutdown clears every speed
        assert "203.0.113" not in out and "33.75" not in out and "/v1/" not in out
        assert hub.proc.returncode == 0, out
        assert traffic_word(tar, eastbound[0].edge_id) == 0
        eta1, _ = poll(lambda eta, names: abs(eta - eta0) <= 1, vport)
        assert abs(eta1 - eta0) <= 1, "the router must not keep the speeds of a stopped hub"

        # A hub that crashed leaves its last speeds behind; its next start clears them.
        for s in eastbound:
            set_traffic_word(tar, s.edge_id, stale)
        poll(lambda eta, names: eta > eta0 * 2 or "South Ave" not in names, vport)
        hub.start(f"{base}/status.json")
        eta2, _ = poll(lambda eta, names: abs(eta - eta0) <= 1, vport)
        assert abs(eta2 - eta0) <= 1
        assert traffic_word(tar, eastbound[0].edge_id) == 0
        assert valhalla.poll() is None
    finally:
        if hub and hub.proc and hub.proc.poll() is None:
            hub.stop()
        valhalla.terminate()
        valhalla.wait(timeout=10)
