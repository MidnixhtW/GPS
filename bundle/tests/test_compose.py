"""docker-compose.yml checks with `docker compose config` (no daemon needed)."""

import json
import os
import shutil
import subprocess

import pytest

from conftest import BUNDLE

pytestmark = pytest.mark.skipif(shutil.which("docker") is None, reason="docker CLI not installed")


@pytest.fixture(scope="module")
def cfg(tmp_path_factory):
    env = tmp_path_factory.mktemp("env") / ".env"
    env.write_text("SITE_ADDRESS=nav.example.org\nACME_EMAIL=\nSTATE=georgia\nNOMINATIM_PASSWORD=x\n")
    out = subprocess.run(
        ["docker", "compose", "-f", str(BUNDLE / "docker-compose.yml"), "--env-file", str(env),
         "--profile", "setup", "config", "--format", "json"],
        check=True, capture_output=True, text=True,
    ).stdout
    return json.loads(out)


def test_only_caddy_publishes_ports(cfg):
    assert [n for n, s in cfg["services"].items() if s.get("ports")] == ["caddy"]
    assert sorted(p["target"] for p in cfg["services"]["caddy"]["ports"]) == [80, 443, 443]


def test_private_services_have_no_logs(cfg):
    for n in ("router", "photon", "nominatim", "photon-import"):
        assert cfg["services"][n]["logging"]["driver"] == "none", n


def test_setup_services_are_profiled(cfg):
    for n in ("builder", "tiles", "nominatim", "photon-import"):
        assert cfg["services"][n]["profiles"] == ["setup"], n
    for n in ("caddy", "hub", "router", "photon"):
        assert "profiles" not in cfg["services"][n], n
        assert cfg["services"][n]["restart"] == "unless-stopped", n


def test_images_pinned(cfg):
    images = [s["image"] for s in cfg["services"].values() if "image" in s]
    assert images
    assert all(":" in i and not i.endswith(":latest") for i in images), images


def test_hub_has_no_dependencies(cfg):
    assert "depends_on" not in cfg["services"]["hub"]


def test_router_reads_only_valhalla(cfg):
    """The router parses requests from the internet: it sees the routing
    graph, read-only, and nothing else (not hub.toml with the feed key)."""
    vols = cfg["services"]["router"]["volumes"]
    assert [(v["source"].rsplit("/", 2)[-2:], v["target"], v.get("read_only")) for v in vols] == [
        (["data", "valhalla"], "/data/valhalla", True)
    ], vols


def test_hub_writes_only_the_traffic_file(cfg):
    vols = {v["target"]: v for v in cfg["services"]["hub"]["volumes"]}
    assert vols["/data"].get("read_only") is True
    assert vols["/data/valhalla/traffic.tar"].get("read_only") in (None, False)
    assert vols["/etc/private-nav/hub.toml"].get("read_only") is True


def test_nominatim_imports_pois(cfg):
    # "address" leaves out shops, hospitals, airports: search must find places.
    assert cfg["services"]["nominatim"]["environment"]["IMPORT_STYLE"] == "full"


def test_heap_sizes_reach_the_containers(tmp_path):
    env = tmp_path / ".env"
    env.write_text("SITE_ADDRESS=nav.example.org\nTILES_HEAP=7g\nPHOTON_HEAP=2g\nPHOTON_IMPORT_HEAP=5g\n")
    out = subprocess.run(
        ["docker", "compose", "-f", str(BUNDLE / "docker-compose.yml"), "--env-file", str(env),
         "--profile", "setup", "config", "--format", "json"],
        check=True, capture_output=True, text=True,
    ).stdout
    svc = json.loads(out)["services"]
    assert svc["tiles"]["environment"]["TILES_HEAP"] == "7g"
    assert svc["photon"]["environment"]["PHOTON_HEAP"] == "2g"
    assert svc["photon-import"]["environment"]["PHOTON_HEAP"] == "5g"


def test_heap_defaults(cfg):
    assert cfg["services"]["tiles"]["environment"]["TILES_HEAP"] == "3g"
    assert cfg["services"]["photon"]["environment"]["PHOTON_HEAP"] == "1500m"
    assert cfg["services"]["photon-import"]["environment"]["PHOTON_HEAP"] == "3g"


def test_logs_rotate(cfg):
    for n, s in cfg["services"].items():
        log = s.get("logging", {})
        if log.get("driver") == "none":
            continue
        assert log.get("driver") == "json-file", n
        assert log["options"]["max-size"] and log["options"]["max-file"], n


def test_runtime_hardening(cfg):
    for n in ("caddy", "hub", "router", "photon"):
        s = cfg["services"][n]
        assert "no-new-privileges:true" in s.get("security_opt", []), n
        assert s.get("cap_drop") == ["ALL"], n
        assert s.get("read_only") is True, n
    assert cfg["services"]["caddy"].get("cap_add") == ["NET_BIND_SERVICE"]
    # The hub reads hub.toml (0640 root:10001) through its group.
    assert cfg["services"]["hub"].get("user") == "10001:10001"
    # Not nominatim: its image runs its tools through sudo (setuid).
    for n in ("builder", "tiles", "photon-import"):
        assert "no-new-privileges:true" in cfg["services"][n].get("security_opt", []), n


def test_caddy_email_option(tmp_path):
    def caddy_env(email):
        env = tmp_path / ".env"
        env.write_text(f"SITE_ADDRESS=nav.example.org\nACME_EMAIL={email}\nSTATE=georgia\n")
        out = subprocess.run(
            ["docker", "compose", "-f", str(BUNDLE / "docker-compose.yml"), "--env-file", str(env), "config", "--format", "json"],
            check=True, capture_output=True, text=True,
        ).stdout
        return json.loads(out)["services"]["caddy"]["environment"]

    assert caddy_env("")["CADDY_EMAIL_OPTION"] == ""
    assert caddy_env("ops@example.org")["CADDY_EMAIL_OPTION"] == "email ops@example.org"


def test_setup_services_follow_setup_data(tmp_path):
    """setup.sh --refresh builds into data/next through SETUP_DATA; the live
    services keep reading ./data."""
    env = tmp_path / ".env"
    env.write_text("SITE_ADDRESS=nav.example.org\n")
    out = subprocess.run(
        ["docker", "compose", "-f", str(BUNDLE / "docker-compose.yml"), "--env-file", str(env),
         "--profile", "setup", "config", "--format", "json"],
        check=True, capture_output=True, text=True,
        env={**os.environ, "SETUP_DATA": "/srv/next", "CONFIG_FILE": "/srv/c.toml"},
    ).stdout
    svc = json.loads(out)["services"]
    for n in ("builder", "tiles", "photon-import"):
        assert any(v["source"] == "/srv/next" and v["target"] == "/data" for v in svc[n]["volumes"]), n
    assert any(v["source"] == "/srv/next/extract.osm.pbf" for v in svc["nominatim"]["volumes"])
    assert any(v["source"] == "/srv/c.toml" for v in svc["builder"]["volumes"])
    for n in ("hub", "router", "photon"):
        assert not any(v["source"].startswith("/srv/next") for v in svc[n]["volumes"]), n
