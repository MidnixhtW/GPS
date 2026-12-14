"""docker-compose.yml checks with `docker compose config` (no daemon needed)."""

import json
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


def test_router_reads_data_read_only(cfg):
    vols = cfg["services"]["router"]["volumes"]
    assert all(v.get("read_only") for v in vols), vols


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
