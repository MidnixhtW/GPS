import json
import os
import subprocess
import tomllib
from datetime import UTC, datetime

from conftest import FIX, HUB, OSM_TIMESTAMP
from privatenav_setup.__main__ import main
from privatenav_setup.config import load_bundle_config
from privatenav_setup.generate import build_info, caddy_env, hub_toml
from privatenav_setup.poly import coverage_geojson, parse_poly, simplify


def coverage():
    return coverage_geojson(parse_poly((FIX / "sample.poly").read_text()))


def test_poly_drops_holes_and_simplifies():
    rings = parse_poly((FIX / "sample.poly").read_text())
    assert len(rings) == 1
    g = coverage_geojson(rings)
    assert g["type"] == "Polygon"
    ring = g["coordinates"][0]
    assert ring[0] == ring[-1] and 4 <= len(ring) < len(rings[0])
    assert all(round(x, 4) == x and round(y, 4) == y for x, y in ring)


def test_multipolygon_for_several_rings():
    text = "two\n1\n 0 0\n 1 0\n 1 1\n 0 0\nEND\n2\n 5 5\n 6 5\n 6 6\n 5 5\nEND\nEND\n"
    g = coverage_geojson(parse_poly(text))
    assert g["type"] == "MultiPolygon" and len(g["coordinates"]) == 2


def test_simplify_keeps_closed_ring_of_four():
    tri = [(0.0, 0.0), (1.0, 0.0), (0.5, 0.001), (0.0, 0.0)]
    out = simplify(tri, 0.1)
    assert out[0] == out[-1] and len(out) >= 4


def test_hub_toml_round_trips():
    cfg = load_bundle_config(FIX / "private-nav.toml")
    t = tomllib.loads(hub_toml(cfg, coverage(), "georgia-202612140600"))
    assert t["name"] == "Georgia Private Nav" and t["trust_proxy"] is True
    assert t["listen"] == "0.0.0.0:8080" and t["database"] == "/var/lib/private-nav/hub.db"
    assert t["source"] == "https://github.com/MidnixhtW/GPS"
    assert t["services"] == {
        "routing": "https://nav.example.org/routing",
        "search": "https://nav.example.org/search",
        "tiles": "https://nav.example.org/tiles/style.json",
        "segments": "https://nav.example.org/segments/georgia-202612140600",
        "places": "https://nav.example.org/places/georgia-202612140600",
    }
    assert t["camera_alerts"] is False
    assert t["traffic"] == {"segments": "/data/segments.csv", "file": "/data/valhalla/traffic.tar"}
    assert t["map"] == {"build_info": "/data/build.json"}
    assert t["feeds"][0]["api_key"] == "test-key"
    assert t["coverage"]["type"] == "Polygon"


def test_hub_toml_escapes_strings(tmp_path):
    cfg = load_bundle_config(FIX / "private-nav.toml")
    cfg.name = 'Quote " and \\ backslash'
    assert tomllib.loads(hub_toml(cfg, coverage(), "v"))["name"] == cfg.name


def test_hub_toml_takes_any_unicode_name():
    """json.dumps would write an emoji as a surrogate pair, which TOML rejects."""
    cfg = load_bundle_config(FIX / "private-nav.toml")
    for name in ("Nav \U0001F697 Atlanta", "Café — ünïcode", "tab\there", "del\x7fhere", "nl\nhere"):
        cfg.name = name
        cfg.feeds[0]["name"] = name
        t = tomllib.loads(hub_toml(cfg, coverage(), "v"))
        assert t["name"] == name and t["feeds"][0]["name"] == name


def test_hub_toml_with_emoji_loads_in_hub(tmp_path):
    cfg = load_bundle_config(FIX / "private-nav.toml")
    cfg.name = "Nav \U0001F697"
    (tmp_path / "hub.toml").write_text(hub_toml(cfg, coverage(), "v"))
    subprocess.run(
        ["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "check_config", "--", str(tmp_path / "hub.toml")],
        check=True,
    )


def test_hub_toml_loads_in_hub(tmp_path):
    cfg = load_bundle_config(FIX / "private-nav.toml")
    (tmp_path / "hub.toml").write_text(hub_toml(cfg, coverage(), "georgia-202612140600"))
    subprocess.run(
        ["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "check_config", "--", str(tmp_path / "hub.toml")],
        check=True,
    )


def test_check_config_rejects_bad(tmp_path):
    (tmp_path / "hub.toml").write_text('name = "x"\n')
    r = subprocess.run(
        ["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "check_config", "--", str(tmp_path / "hub.toml")],
        capture_output=True,
        text=True,
    )
    assert r.returncode == 1 and r.stderr.strip()


def test_caddy_env():
    cfg = load_bundle_config(FIX / "private-nav.toml")
    env = caddy_env(cfg)
    assert "SITE_ADDRESS=nav.example.org\n" in env and "ACME_EMAIL=ops@example.org\n" in env
    assert "STATE=georgia\n" in env
    # Heap sizes: defaults unless private-nav.toml sets them.
    assert "TILES_HEAP=3g\n" in env and "PHOTON_HEAP=1500m\n" in env and "PHOTON_IMPORT_HEAP=3g\n" in env
    cfg.memory = {"tiles_heap": "6g", "photon_heap": "2g", "photon_import_heap": "5g"}
    env = caddy_env(cfg)
    assert "TILES_HEAP=6g\n" in env and "PHOTON_HEAP=2g\n" in env and "PHOTON_IMPORT_HEAP=5g\n" in env
    assert all(line.count("=") == 1 for line in env.splitlines())


def test_build_info_reads_pbf_header(sample_pbf):
    bi = build_info("sample", sample_pbf, datetime(2026, 12, 14, 6, 0, tzinfo=UTC))
    assert bi["version"] == "sample-202612140600"
    assert bi["state"] == "sample" and bi["valhalla_version"] == "3.9.3"
    assert bi["osm_timestamp"] == OSM_TIMESTAMP
    assert bi["built_at"] == "2026-12-14T06:00:00Z"


def test_cli_prepare_and_finalize(tmp_path, sample_pbf):
    data = tmp_path / "data"
    assert main(["prepare", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) == 0
    urls = json.loads((data / "urls.json").read_text())
    assert urls["pbf"].endswith("georgia-latest.osm.pbf")
    (data / "extract.osm.pbf").write_bytes(sample_pbf.read_bytes())
    (data / "extract.poly").write_text((FIX / "sample.poly").read_text())
    assert main(["finalize", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) == 0
    bi = json.loads((data / "build.json").read_text())
    assert bi["version"].startswith("georgia-")
    hub = tomllib.loads((data / "hub" / "hub.toml").read_text())
    assert hub["services"]["segments"].endswith(bi["version"])
    # hub.toml holds the feed key: readable by root and the hub's group only.
    st = (data / "hub" / "hub.toml").stat()
    assert st.st_mode & 0o777 == 0o640
    if os.geteuid() == 0:
        assert (st.st_uid, st.st_gid) == (0, 10001)
    assert not list((data / "hub").glob("*.tmp"))
    assert "SITE_ADDRESS=nav.example.org" in (data / "bundle.env").read_text()


def test_cli_prepare_bad_config_fails(tmp_path, capsys):
    p = tmp_path / "c.toml"
    p.write_text('state = "gorgia"\ndomain = "x.org"\nname = "x"\n')
    assert main(["prepare", "--config", str(p), "--data", str(tmp_path / "data")]) != 0
    assert "georgia" in capsys.readouterr().err
    assert not (tmp_path / "data" / "urls.json").exists()


def test_hub_toml_camera_flag_needs_config_and_built_cameras():
    cfg = load_bundle_config(FIX / "private-nav.toml")
    assert tomllib.loads(hub_toml(cfg, coverage(), "v", cameras_built=True))["camera_alerts"] is False
    cfg.camera_alerts = True
    # Turned on after the map was built without cameras: the app must not offer alerts that never fire.
    assert tomllib.loads(hub_toml(cfg, coverage(), "v", cameras_built=False))["camera_alerts"] is False
    assert tomllib.loads(hub_toml(cfg, coverage(), "v", cameras_built=True))["camera_alerts"] is True
