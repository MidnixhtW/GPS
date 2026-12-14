"""Hub-only bundle (bundle/hub-only: Caddy + hub) and the full bundle's optional pack mirror (plan Task 41, spec §7.1)."""

import json
import os
import shutil
import subprocess
import tomllib

import pytest

from conftest import BUNDLE, HUB, REPO

HUB_ONLY = BUNDLE / "hub-only"
needs_docker = pytest.mark.skipif(shutil.which("docker") is None, reason="docker CLI not installed")
needs_openssl3 = pytest.mark.skipif(
    shutil.which("openssl") is None
    or not subprocess.run(["openssl", "version"], capture_output=True, text=True).stdout.startswith("OpenSSL 3"),
    reason="needs OpenSSL 3",
)


def compose_config(compose, env_text, *profiles):
    env = compose.parent / ".env.test"
    env.write_text(env_text)
    try:
        args = ["docker", "compose", "-f", str(compose), "--env-file", str(env)]
        for p in profiles:
            args += ["--profile", p]
        out = subprocess.run([*args, "config", "--format", "json"], check=True, capture_output=True, text=True).stdout
    finally:
        env.unlink()
    return json.loads(out)


@pytest.fixture(scope="module")
def hub_only_cfg():
    return compose_config(HUB_ONLY / "docker-compose.yml", "SITE_ADDRESS=hub.example.org\nACME_EMAIL=\n")


@pytest.fixture(scope="module")
def full_cfg():
    return compose_config(BUNDLE / "docker-compose.yml", "SITE_ADDRESS=nav.example.org\nACME_EMAIL=\nSTATE=georgia\n", "setup")


@needs_docker
def test_compose_has_only_caddy_and_hub(hub_only_cfg):
    assert sorted(hub_only_cfg["services"]) == ["caddy", "hub"]
    assert [n for n, s in hub_only_cfg["services"].items() if s.get("ports")] == ["caddy"]
    hub = hub_only_cfg["services"]["hub"]
    vols = {v["target"]: v for v in hub["volumes"]}
    assert set(vols) == {"/etc/private-nav/hub.toml", "/var/lib/private-nav"}
    assert vols["/etc/private-nav/hub.toml"].get("read_only") is True
    caddy = {v["target"]: v for v in hub_only_cfg["services"]["caddy"]["volumes"]}
    assert caddy["/srv/packs"].get("read_only") is True and caddy["/etc/caddy/Caddyfile"].get("read_only") is True
    assert "depends_on" not in hub


@needs_docker
def test_hardening_matches_full_bundle(hub_only_cfg, full_cfg):
    keys = ("security_opt", "cap_drop", "cap_add", "read_only", "tmpfs", "restart", "logging", "user", "image")
    for n in ("caddy", "hub"):
        mine, full = hub_only_cfg["services"][n], full_cfg["services"][n]
        for k in keys:
            assert mine.get(k) == full.get(k), (n, k)
        assert mine["logging"]["driver"] == "json-file" and mine["logging"]["options"]["max-file"] == "3"
    # The tiny-server target (spec §7.1): the hub is held to 256 MB.
    assert int(hub_only_cfg["services"]["hub"]["mem_limit"]) == 256 * 1024 * 1024


def test_caddyfile_logs_off_like_the_full_bundle():
    """The same global logging block as the full bundle's Caddyfile, and no `log` directive anywhere."""
    def global_block(text):
        return text[text.index("{"):text.index("}") + 1]

    mine = (HUB_ONLY / "Caddyfile").read_text()
    full = (BUNDLE / "caddy/Caddyfile").read_text()
    strip = lambda t: [l.strip() for l in global_block(t).splitlines() if l.strip()]  # noqa: E731
    assert strip(mine) == strip(full)
    for text in (mine, full):
        body = [l.strip() for l in text.splitlines() if l.strip() and not l.strip().startswith("#")]
        assert not any(l == "log" or l.startswith("log ") and "default" not in l for l in body), body


def test_hub_only_caddy_routes(tmp_path):
    """Hub paths go to the hub, /packs/* is the static mirror, everything else is 404; nothing about a request is
    logged."""
    from test_caddy import Caddy, free_port, upstream

    hub = upstream("hub")
    packs = tmp_path / "pack-mirror"
    (packs / "packs").mkdir(parents=True)
    (packs / "packs/catalog.json").write_text('{"format": 1}')
    (tmp_path / "secret.txt").write_text("outside the mirror")
    port = free_port()
    env = {
        "PATH": os.environ["PATH"], "HOME": str(tmp_path), "XDG_DATA_HOME": str(tmp_path / "x1"),
        "XDG_CONFIG_HOME": str(tmp_path / "x2"), "SITE_ADDRESS": f"http://127.0.0.1:{port}",
        "HUB_UPSTREAM": f"127.0.0.1:{hub.server_port}", "PACKS_ROOT": str(packs), "PORT": str(port),
    }
    c = Caddy(tmp_path, env, config=HUB_ONLY / "Caddyfile")
    try:
        assert c.get("/.well-known/private-nav").upstream == "hub"
        assert c.get("/v1/speeds?tile=12/1087/1639").upstream == "hub"
        assert c.get("/status").upstream == "hub"
        assert json.loads(c.get("/packs/packs/catalog.json").body) == {"format": 1}
        for p in ("/routing/route", "/search/api?q=x", "/tiles/style.json", "/", "/packs/../secret.txt",
                  "/packs/%2e%2e/secret.txt"):
            assert c.get(p).status == 404, p
        out = c.stop_and_read_output()
    finally:
        if c.proc.poll() is None:
            c.stop_and_read_output()
        hub.shutdown()
    for needle in ("12/1087/1639", "catalog.json", "remote_ip", "client_ip", "127.0.0.1:"):
        assert needle not in out, f"{needle!r} in caddy output:\n{out}"


def test_placeholder_public_key_verifies_nothing():
    key = json.loads((HUB_ONLY / "pack-public-key.json").read_text())
    assert key["key_id"] == "placeholder" and key["public_key"] == ""


# --- setup.sh -------------------------------------------------------------------------------------------------------

@pytest.fixture
def hub_bundle(tmp_path):
    """A copy of bundle/hub-only next to a copy of tools/ (setup.sh finds ../../tools), so setup writes only here."""
    b = tmp_path / "repo/bundle/hub-only"
    shutil.copytree(HUB_ONLY, b)
    shutil.copytree(REPO / "tools", tmp_path / "repo/tools")
    return b


def write_config(b, url, **extra):
    lines = ['name = "Fixture Hub"', 'domain = "hub.example.org"', 'pack = "fixture"', f'catalog = "{url}/packs/catalog.json"']
    lines += [f"{k} = {json.dumps(v)}" for k, v in extra.items()]
    (b / "hub-only.toml").write_text("\n".join(lines) + "\n")


def run_hub_setup(b, pubkey=None, *args):
    env = {**os.environ, "NO_PROXY": "127.0.0.1,localhost", "no_proxy": "127.0.0.1,localhost"}
    env.pop("PN_PACK_PUBKEY", None)
    if pubkey is not None:
        env["PN_PACK_PUBKEY"] = str(pubkey)
    return subprocess.run(["bash", str(b / "setup.sh"), *args], cwd=b, env=env, capture_output=True, text=True)


def check_in_hub(path):
    subprocess.run(["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "check_config", "--",
                    str(path)], check=True)


@needs_openssl3
def test_setup_writes_hub_toml_from_fixture_catalog(served, hub_bundle, tmp_path):
    root, url = served
    write_config(hub_bundle, url)
    r = run_hub_setup(hub_bundle, tmp_path / "pack-pub.json")
    assert r.returncode == 0, r.stdout + r.stderr
    toml_path = hub_bundle / "data/hub/hub.toml"
    t = tomllib.loads(toml_path.read_text())
    manifest = json.loads((root / "pack-fixture-2026-12-14/manifest.json").read_text())
    assert t["name"] == "Fixture Hub" and t["trust_proxy"] is True
    assert t["coverage"] == manifest["coverage"]
    assert "services" not in t or not {"routing", "tiles", "search", "packs"} & set(t["services"])
    pub = json.loads((tmp_path / "pack-pub.json").read_text())
    assert t["packs"] == {
        "catalog": f"{url}/packs/catalog.json",
        "public_keys": [{"key_id": "pn-t", "public_key": pub["public_key"]}],
        "ids": ["fixture"],
        "dir": "/var/lib/private-nav/packs",
    }
    assert "traffic" not in t and "map" not in t
    env = (hub_bundle / ".env").read_text()
    assert "SITE_ADDRESS=hub.example.org\n" in env
    check_in_hub(toml_path)
    assert (hub_bundle / "pack-mirror").is_dir() and not any((hub_bundle / "pack-mirror").iterdir())

    # With the mirror on: the whole catalog is copied and the hub advertises it on its own host.
    write_config(hub_bundle, url, mirror=True)
    r = run_hub_setup(hub_bundle, tmp_path / "pack-pub.json")
    assert r.returncode == 0, r.stdout + r.stderr
    assert (hub_bundle / "pack-mirror/packs/catalog.json").read_bytes() == (root / "packs/catalog.json").read_bytes()
    assert (hub_bundle / "pack-mirror/pack-fixture-2026-12-14/manifest.json.sig").exists()
    t = tomllib.loads(toml_path.read_text())
    assert t["services"] == {"packs": "https://hub.example.org/packs/packs/catalog.json"}
    check_in_hub(toml_path)


@needs_openssl3
def test_setup_refuses_unverified_catalog(served, hub_bundle, tmp_path):
    root, url = served
    write_config(hub_bundle, url)
    toml_path = hub_bundle / "data/hub/hub.toml"

    # The placeholder key in the bundle verifies nothing: setup says why and writes nothing.
    r = run_hub_setup(hub_bundle)
    assert r.returncode != 0 and "signing key" in r.stderr, r.stderr
    assert not toml_path.exists()

    # Another key.
    other = tmp_path / "other.json"
    other.write_text(json.dumps({"key_id": "pn-t", "public_key": "M/zTi93fbTxnjA/IHEKr46sbuE9AA+ceN0K8L3Yo9E0="}))
    r = run_hub_setup(hub_bundle, other)
    assert r.returncode != 0 and "catalog" in r.stderr, r.stderr
    assert not toml_path.exists()

    # A pack the catalog doesn't list.
    (hub_bundle / "hub-only.toml").write_text((hub_bundle / "hub-only.toml").read_text().replace('"fixture"', '"nowhere"'))
    r = run_hub_setup(hub_bundle, tmp_path / "pack-pub.json")
    assert r.returncode != 0 and "nowhere" in r.stderr, r.stderr
    assert not toml_path.exists()
    write_config(hub_bundle, url)

    # A manifest changed after signing.
    m = root / "pack-fixture-2026-12-14/manifest.json"
    m.write_text(m.read_text().replace('"Fixture"', '"Fixturf"'))
    r = run_hub_setup(hub_bundle, tmp_path / "pack-pub.json")
    assert r.returncode != 0 and "manifest" in r.stderr, r.stderr
    assert not toml_path.exists()

    # A catalog changed after signing.
    c = root / "packs/catalog.json"
    c.write_text(c.read_text().replace("2026-12-14T05:00:00Z", "2026-12-15T05:00:00Z"))
    r = run_hub_setup(hub_bundle, tmp_path / "pack-pub.json")
    assert r.returncode != 0 and "catalog" in r.stderr, r.stderr
    assert not toml_path.exists()


def test_setup_names_an_old_openssl(hub_bundle, tmp_path):
    # pack-key.sh needs OpenSSL 3; an older one is named up front, never reported as a catalog that "does not verify".
    write_config(hub_bundle, "https://packs.example.org")
    fake = tmp_path / "bin"
    fake.mkdir()
    (fake / "openssl").write_text("#!/bin/sh\necho 'OpenSSL 1.1.1w  11 Sep 2023'\n")
    (fake / "openssl").chmod(0o755)
    env = {**os.environ, "PATH": f"{fake}:{os.environ['PATH']}"}
    env.pop("PN_PACK_PUBKEY", None)
    r = subprocess.run(["bash", str(hub_bundle / "setup.sh")], cwd=hub_bundle, env=env, capture_output=True, text=True)
    assert r.returncode != 0 and "OpenSSL 3" in r.stderr and "does not verify" not in r.stderr, r.stderr
    assert not (hub_bundle / "data/hub/hub.toml").exists()


@pytest.mark.parametrize("bad, field", [
    ('domain = "https://hub.example.org"', "domain"),
    ('pack = "../x"', "pack"),
    ('catalog = "http://example.org/catalog.json"', "catalog"),
    ("mirror = 1", "mirror"),
])
def test_setup_checks_config(hub_bundle, bad, field):
    write_config(hub_bundle, "https://github.com/o/r/releases/download")
    text = (hub_bundle / "hub-only.toml").read_text()
    key = bad.split(" ")[0]
    lines = [l for l in text.splitlines() if not l.startswith(key + " ")] + [bad]
    (hub_bundle / "hub-only.toml").write_text("\n".join(lines) + "\n")
    r = run_hub_setup(hub_bundle)
    assert r.returncode == 2 and field in r.stderr, r.stderr
    assert not (hub_bundle / "data").exists()


def test_example_config_loads(hub_bundle):
    shutil.copy(hub_bundle / "hub-only.example.toml", hub_bundle / "hub-only.toml")
    r = subprocess.run(["python3", "-I", str(hub_bundle / "hub_only.py"), "config", str(hub_bundle / "hub-only.toml")],
                       capture_output=True, text=True, check=True)
    values = dict(l.split("=", 1) for l in r.stdout.splitlines())
    assert values["PACK"] == "georgia" and values["MIRROR"] == "0"
    assert values["CATALOG"] == "https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json"


def test_shellcheck():
    assert shutil.which("shellcheck"), "shellcheck missing: pip install -r requirements.txt"
    subprocess.run(["shellcheck", str(HUB_ONLY / "setup.sh"), str(BUNDLE / "setup.sh")], check=True)
    assert os.access(HUB_ONLY / "setup.sh", os.X_OK)


# --- the full bundle's pack mirror ----------------------------------------------------------------------------------

def test_full_bundle_mirror_option(tmp_path):
    from privatenav_setup.config import load_bundle_config
    from privatenav_setup.generate import caddy_env, hub_toml

    from conftest import FIX

    cfg = load_bundle_config(FIX / "private-nav.toml")
    assert cfg.pack_mirror is False and "PACK_MIRROR=0\n" in caddy_env(cfg)
    cov = {"type": "Polygon", "coordinates": [[[0, 0], [1, 0], [1, 1], [0, 0]]]}
    t = tomllib.loads(hub_toml(cfg, cov, "georgia-1"))
    assert "packs" not in t["services"] and "packs" not in t
    cfg.pack_mirror = True
    assert "PACK_MIRROR=1\n" in caddy_env(cfg)
    t = tomllib.loads(hub_toml(cfg, cov, "georgia-1"))
    assert t["services"]["packs"] == "https://nav.example.org/packs/packs/catalog.json"
    # The [packs] block (segment lists for v2 apps' key items) is written only with a real public key, never with
    # the placeholder that verifies nothing.
    placeholder = json.loads((HUB_ONLY / "pack-public-key.json").read_text())
    assert "packs" not in tomllib.loads(hub_toml(cfg, cov, "georgia-1", pack_key=placeholder))
    key = {"key_id": "pn-2027a", "public_key": "M/zTi93fbTxnjA/IHEKr46sbuE9AA+ceN0K8L3Yo9E0="}
    text = hub_toml(cfg, cov, "georgia-1", pack_key=key)
    assert tomllib.loads(text)["packs"] == {
        "catalog": "https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json",
        "public_keys": [key],
        "ids": ["georgia"],
        "dir": "/var/lib/private-nav/packs",
    }
    (tmp_path / "hub.toml").write_text(text)
    check_in_hub(tmp_path / "hub.toml")


@needs_docker
def test_full_bundle_serves_the_mirror(full_cfg):
    caddy = {v["target"]: v for v in full_cfg["services"]["caddy"]["volumes"]}
    assert caddy["/srv/packs"].get("read_only") is True and caddy["/srv/packs"]["source"].endswith("/pack-mirror")
    builder = {v["target"]: v for v in full_cfg["services"]["builder"]["volumes"]}
    assert builder["/pack-public-key.json"].get("read_only") is True
    assert builder["/pack-public-key.json"]["source"].endswith("hub-only/pack-public-key.json")
