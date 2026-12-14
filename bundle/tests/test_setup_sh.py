"""setup.sh against a fake `docker` that logs its arguments and creates the
files each stage is expected to create."""

import hashlib
import io
import json
import os
import shutil
import subprocess
import zipfile
from pathlib import Path

import pytest

from conftest import BUNDLE, FIX

FAKE_DOCKER = r'''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
args = sys.argv[1:]
with open(os.environ["FAKE_DOCKER_LOG"], "a") as f:
    f.write(json.dumps(args) + "\n")
data = Path(os.environ.get("SETUP_DATA", "./data"))
def touch(rel, text="x"):
    p = data / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text)
if "builder" in args:
    stage = args[args.index("builder") + 1]
    if stage == "prepare":
        if os.environ.get("FAKE_PREPARE_FAIL"):
            print("private-nav.toml: state: 'gorgia' is not a US state", file=sys.stderr)
            sys.exit(2)
        touch("urls.json", "{}")
        state = os.environ.get("FAKE_STATE", "georgia")
        touch("bundle.env", f"SITE_ADDRESS=nav.example.org\nACME_EMAIL=\nSTATE={state}\n")
    elif stage == "download":
        touch("extract.osm.pbf"); touch("extract.poly")
    elif stage == "routing":
        touch("valhalla/traffic.tar"); touch("segments.csv")
    elif stage == "www":
        touch("www/tiles/style.json")
    elif stage == "finalize":
        touch("build.json", "{}"); touch("hub/hub.toml")
        touch("bundle.env", "SITE_ADDRESS=nav.example.org\nACME_EMAIL=\nSTATE=georgia\n")
elif "tiles" in args and "run" in args:
    touch("www/tiles/georgia.pmtiles")
elif "photon-import" in args:
    (data / "photon").mkdir(parents=True, exist_ok=True)
sys.exit(0)
'''


@pytest.fixture
def tmp_bundle(tmp_path):
    b = tmp_path / "bundle"
    b.mkdir()
    shutil.copy(BUNDLE / "setup.sh", b / "setup.sh")
    shutil.copy(BUNDLE / "docker-compose.yml", b / "docker-compose.yml")
    shutil.copy(FIX / "private-nav.toml", b / "private-nav.toml")
    fake = tmp_path / "bin"
    fake.mkdir()
    (fake / "docker").write_text(FAKE_DOCKER)
    (fake / "docker").chmod(0o755)
    return b


def run_setup(b, *args, check=True, extra_env=None):
    env = dict(os.environ, PATH=f"{b.parent / 'bin'}:{os.environ['PATH']}",
               FAKE_DOCKER_LOG=str(b / "docker.log"), SETUP_POLL_SECONDS="0")
    env.pop("SETUP_DATA", None)
    env.update(extra_env or {})
    return subprocess.run(["bash", str(b / "setup.sh"), *args], cwd=b, env=env,
                          capture_output=True, text=True, check=check)


def docker_calls(b):
    log = b / "docker.log"
    return [json.loads(l) for l in log.read_text().splitlines()] if log.exists() else []


def stages_run(b):
    out = []
    for c in docker_calls(b):
        if "builder" in c:
            s = c[c.index("builder") + 1]
        elif "run" in c and "tiles" in c:
            s = "tiles"
        elif "up" in c and "nominatim" in c:
            s = "search"
        else:
            continue
        if not out or out[-1] != s:
            out.append(s)
    return out


def clear_log(b):
    (b / "docker.log").unlink(missing_ok=True)


def test_stage_order(tmp_bundle):
    r = run_setup(tmp_bundle)
    assert stages_run(tmp_bundle) == ["prepare", "download", "routing", "tiles", "www", "search", "finalize"]
    for s in ("prepare", "download", "routing", "tiles", "www", "search", "finalize"):
        assert f"==> {s}" in r.stdout
        assert (tmp_bundle / f"data/.done-{s}").exists()
    assert "docker compose up -d" in r.stdout and "https://nav.example.org/status" in r.stdout
    env = (tmp_bundle / ".env").read_text()
    assert "SITE_ADDRESS=nav.example.org" in env and "NOMINATIM_PASSWORD=" in env


def test_rerun_skips_done_stages(tmp_bundle):
    run_setup(tmp_bundle)
    clear_log(tmp_bundle)
    run_setup(tmp_bundle)
    assert stages_run(tmp_bundle) == []


def test_bad_config_stops_before_download(tmp_bundle):
    r = run_setup(tmp_bundle, check=False, extra_env={"FAKE_PREPARE_FAIL": "1"})
    assert r.returncode != 0 and stages_run(tmp_bundle) == ["prepare"]
    assert "gorgia" in r.stderr
    assert not (tmp_bundle / "data/.done-prepare").exists()


def test_missing_config_is_explained(tmp_bundle):
    (tmp_bundle / "private-nav.toml").unlink()
    r = run_setup(tmp_bundle, check=False)
    assert r.returncode != 0 and "private-nav.example.toml" in r.stderr
    assert docker_calls(tmp_bundle) == []


def test_search_stage_removes_nominatim(tmp_bundle):
    run_setup(tmp_bundle)
    calls = docker_calls(tmp_bundle)
    up = next(i for i, c in enumerate(calls) if "up" in c and "nominatim" in c)
    imp = next(i for i, c in enumerate(calls) if "photon-import" in c)
    rm = [i for i, c in enumerate(calls) if "rm" in c and "nominatim" in c]
    vol = [i for i, c in enumerate(calls) if c[:2] == ["volume", "rm"] and any("nominatim" in a for a in c)]
    assert up < imp < max(rm) and max(vol) > imp


def test_refresh_swaps_atomically(tmp_bundle):
    run_setup(tmp_bundle)
    (tmp_bundle / "data/segments.csv").write_text("old build")
    clear_log(tmp_bundle)
    run_setup(tmp_bundle, "--refresh")
    assert stages_run(tmp_bundle) == ["prepare", "download", "routing", "tiles", "www", "search", "finalize"]
    assert (tmp_bundle / "data/previous").is_dir() and not (tmp_bundle / "data/next").exists()
    assert (tmp_bundle / "data/previous/segments.csv").read_text() == "old build"
    assert (tmp_bundle / "data/segments.csv").read_text() == "x"
    assert (tmp_bundle / "data/.done-finalize").exists()
    clear_log(tmp_bundle)
    run_setup(tmp_bundle, "--refresh")
    assert not (tmp_bundle / "data/previous/previous").exists()


def test_config_change_rebuilds_style_and_server_config(tmp_bundle):
    run_setup(tmp_bundle)
    cfg = tmp_bundle / "private-nav.toml"
    cfg.write_text(cfg.read_text().replace("nav.example.org", "maps.example.org"))
    clear_log(tmp_bundle)
    r = run_setup(tmp_bundle)
    assert stages_run(tmp_bundle) == ["prepare", "www", "finalize"]
    assert "changed" in r.stdout
    clear_log(tmp_bundle)
    run_setup(tmp_bundle)
    assert stages_run(tmp_bundle) == []


def test_state_change_needs_refresh(tmp_bundle):
    run_setup(tmp_bundle)
    cfg = tmp_bundle / "private-nav.toml"
    cfg.write_text(cfg.read_text().replace('"georgia"', '"alabama"'))
    clear_log(tmp_bundle)
    r = run_setup(tmp_bundle, check=False, extra_env={"FAKE_STATE": "alabama"})
    assert r.returncode != 0 and "--refresh" in r.stderr
    assert stages_run(tmp_bundle) == ["prepare"]
    r = run_setup(tmp_bundle, check=False, extra_env={"FAKE_STATE": "alabama"})
    assert r.returncode != 0 and "--refresh" in r.stderr
    clear_log(tmp_bundle)
    run_setup(tmp_bundle, "--refresh", extra_env={"FAKE_STATE": "alabama"})
    assert stages_run(tmp_bundle) == ["prepare", "download", "routing", "tiles", "www", "search", "finalize"]


def test_shellcheck_clean():
    scripts = [BUNDLE / p for p in ("setup.sh", "tiles/build.sh", "photon/import.sh",
                                    "photon/entrypoint.sh", "router/entrypoint.sh")]
    subprocess.run(["bash", "-n", str(BUNDLE / "setup.sh")], check=True)
    # shellcheck-py is pinned in requirements.txt; conftest puts the venv on PATH.
    assert shutil.which("shellcheck"), "shellcheck missing: pip install -r requirements.txt"
    subprocess.run(["shellcheck", *map(str, scripts)], check=True)


# --- builder stages used by setup.sh ---------------------------------------

def assets_zip(tmp_path) -> tuple[Path, str]:
    """A small archive shaped like GitHub's basemaps-assets zip."""
    files = {
        "fonts/OFL.txt": b"license",
        "fonts/Noto Sans Regular/0-255.pbf": b"glyphs-r",
        "fonts/Noto Sans Medium/0-255.pbf": b"glyphs-m",
        "fonts/Noto Sans Italic/0-255.pbf": b"glyphs-i",
        "sprites/v4/light.json": b"{}",
        "sprites/v4/light.png": b"png",
    }
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for p, data in files.items():
            z.writestr(f"basemaps-assets-abc/{p}", data)
        z.writestr("basemaps-assets-abc/fonts/Noto Sans Devanagari Regular v1/0-255.pbf", b"unused")
        z.writestr("basemaps-assets-abc/sprites/v3/light.json", b"old")
    path = tmp_path / "assets.zip"
    path.write_bytes(buf.getvalue())
    h = hashlib.sha256()
    for p in sorted(files):
        h.update(f"{p}\0{hashlib.sha256(files[p]).hexdigest()}\n".encode())
    return path, h.hexdigest()


def test_www_stage_fills_style(tmp_path, monkeypatch):
    from privatenav_setup import www
    from privatenav_setup.__main__ import main

    zpath, tree = assets_zip(tmp_path)
    monkeypatch.setenv("ASSETS_ZIP", str(zpath))
    monkeypatch.setattr(www, "ASSETS_TREE_SHA256", tree)
    data = tmp_path / "data"
    args = ["www", "--config", str(FIX / "private-nav.toml"), "--data", str(data),
            "--template", str(BUNDLE / "www-template/style.json")]
    assert main(args) == 0
    text = (data / "www/tiles/style.json").read_text()
    assert "{TILES_URL}" not in text and "{ASSETS_URL}" not in text
    style = json.loads(text)
    assert style["sources"]["protomaps"]["url"] == "pmtiles://https://nav.example.org/tiles/georgia.pmtiles"
    assert style["glyphs"] == "https://nav.example.org/tiles/fonts/{fontstack}/{range}.pbf"
    assert style["sprite"] == "https://nav.example.org/tiles/sprites/v4/light"
    assert "OpenStreetMap contributors" in style["sources"]["protomaps"]["attribution"]
    assert (data / "www/tiles/fonts/Noto Sans Regular/0-255.pbf").read_bytes() == b"glyphs-r"
    assert (data / "www/tiles/sprites/v4/light.png").exists()
    assert not (data / "www/tiles/sprites/v3").exists()
    assert not (data / "www/tiles/fonts/Noto Sans Devanagari Regular v1").exists()


def test_www_stage_rejects_wrong_assets(tmp_path, monkeypatch, capsys):
    from privatenav_setup import www
    from privatenav_setup.__main__ import main

    zpath, _ = assets_zip(tmp_path)
    monkeypatch.setenv("ASSETS_ZIP", str(zpath))
    monkeypatch.setattr(www, "ASSETS_TREE_SHA256", "0" * 64)
    data = tmp_path / "data"
    assert main(["www", "--config", str(FIX / "private-nav.toml"), "--data", str(data),
                 "--template", str(BUNDLE / "www-template/style.json")]) != 0
    assert "checksum" in capsys.readouterr().err
    assert not (data / "www/tiles/fonts").exists()


def test_style_template_fonts_are_shipped():
    style = json.loads((BUNDLE / "www-template/style.json").read_text())
    fonts = set()
    for layer in style["layers"]:
        f = layer.get("layout", {}).get("text-font")
        if f:
            fonts.update(x for x in json.dumps(f).split('"') if x.startswith("Noto"))
    from privatenav_setup.www import FONT_DIRS

    assert fonts <= set(FONT_DIRS)


def test_download_stage_checks_md5(tmp_path):
    from privatenav_setup.__main__ import main

    src = tmp_path / "src"
    src.mkdir()
    (src / "s.osm.pbf").write_bytes(b"pbf-bytes")
    md5 = hashlib.md5(b"pbf-bytes").hexdigest()
    (src / "s.osm.pbf.md5").write_text(f"{md5}  s.osm.pbf\n")
    (src / "s.poly").write_text((FIX / "sample.poly").read_text())
    data = tmp_path / "data"
    data.mkdir()
    urls = {"pbf": (src / "s.osm.pbf").as_uri(), "md5": (src / "s.osm.pbf.md5").as_uri(), "poly": (src / "s.poly").as_uri()}
    (data / "urls.json").write_text(json.dumps(urls))
    assert main(["download", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) == 0
    assert (data / "extract.osm.pbf").read_bytes() == b"pbf-bytes"
    assert (data / "extract.poly").exists()

    (src / "s.osm.pbf.md5").write_text("0" * 32 + "  s.osm.pbf\n")
    (data / "extract.osm.pbf").unlink()
    assert main(["download", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) != 0
    assert not (data / "extract.osm.pbf").exists()


def test_finalize_without_poly_uses_pbf_bounds(tmp_path, sample_pbf):
    import tomllib

    from privatenav_setup.__main__ import main

    data = tmp_path / "data"
    data.mkdir()
    (data / "extract.osm.pbf").write_bytes(sample_pbf.read_bytes())
    assert main(["finalize", "--config", str(FIX / "private-nav.toml"), "--data", str(data)]) == 0
    cov = tomllib.loads((data / "hub/hub.toml").read_text())["coverage"]
    assert cov["type"] == "Polygon"
    xs = [p[0] for p in cov["coordinates"][0]]
    assert min(xs) <= -84.39 and max(xs) >= -84.38
