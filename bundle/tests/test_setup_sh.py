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
with open(os.environ["FAKE_DOCKER_LOG"] + ".env", "a") as f:
    f.write(json.dumps({k: os.environ.get(k) for k in
                        ("SETUP_DATA", "TILES_HEAP", "PHOTON_IMPORT_HEAP")}) + "\n")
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
        heaps = os.environ.get("FAKE_HEAPS", "")
        touch("bundle.env", f"SITE_ADDRESS=nav.example.org\nACME_EMAIL=\nSTATE={state}\n{heaps}")
    elif stage == "download":
        touch("extract.osm.pbf"); touch("extract.poly")
    elif stage == "routing":
        touch("valhalla/traffic.tar"); touch("segments.csv")
    elif stage == "www":
        touch("www/tiles/style.json")
    elif stage == "finalize":
        touch("build.json", "{}"); touch("hub/hub.toml")
        heaps = os.environ.get("FAKE_HEAPS", "")
        touch("bundle.env", f"SITE_ADDRESS=nav.example.org\nACME_EMAIL=\nSTATE=georgia\n{heaps}")
    elif stage == "swap":
        # The real swap, as the builder container runs it (as root).
        from privatenav_setup import swap as swap_mod
        crash_after = int(os.environ.get("FAKE_SWAP_CRASH_AFTER", "0"))
        if crash_after:
            real, n = swap_mod._rename, [0]
            def flaky(src, dst):
                real(src, dst)
                n[0] += 1
                if n[0] == crash_after:
                    print("killed mid-swap", file=sys.stderr)
                    os._exit(137)
            swap_mod._rename = flaky
        try:
            swap_mod.swap(data)
        except swap_mod.SwapError as e:
            print(f"swap: {e}", file=sys.stderr)
            sys.exit(1)
elif "exec" in args and "nominatim" in args:
    if os.environ.get("FAKE_NOMINATIM") in ("never-ready", "dies"):
        sys.exit(1)
elif "ps" in args and "nominatim" in args:
    if os.environ.get("FAKE_NOMINATIM") == "never-ready":
        print("0123abcd")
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


def docker_envs(b):
    log = b / "docker.log.env"
    return [json.loads(l) for l in log.read_text().splitlines()] if log.exists() else []


def docker_calls(b):
    log = b / "docker.log"
    return [json.loads(l) for l in log.read_text().splitlines()] if log.exists() else []


def stages_run(b):
    out = []
    for c in docker_calls(b):
        if "builder" in c:
            s = c[c.index("builder") + 1]
            if s == "swap":  # not a build stage; see test_refresh_swap_runs_in_root_builder
                continue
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
    (b / "docker.log.env").unlink(missing_ok=True)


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


def test_refresh_swap_runs_in_root_builder(tmp_bundle):
    """The swap and the cleanup of data/previous run in the builder container
    (root), against ./data, after every stage has finished."""
    run_setup(tmp_bundle)
    clear_log(tmp_bundle)
    run_setup(tmp_bundle, "--refresh")
    calls, envs = docker_calls(tmp_bundle), docker_envs(tmp_bundle)
    swaps = [i for i, c in enumerate(calls) if "builder" in c and c[c.index("builder") + 1] == "swap"]
    assert len(swaps) == 1
    assert calls[swaps[0]][:5] == ["compose", "--profile", "setup", "run", "--rm"]
    assert envs[swaps[0]]["SETUP_DATA"] == "./data"
    fin = max(i for i, c in enumerate(calls) if "finalize" in c)
    assert fin < swaps[0]


def host_tool_guards(b):
    """mv and rm that refuse to touch anything under data/ except setup's
    own stage markers: setup.sh must leave build directories to the builder."""
    guard = r'''#!/usr/bin/env bash
for a in "$@"; do
  case "$a" in
    *data/*.done-*|*data/next/.done-*|*data/.config-sha256|*data/next/.config-sha256) ;;
    *data/*|data|./data) echo "host $(basename "$0") touched $a" >&2; exit 99 ;;
  esac
done
exec /bin/$(basename "$0") "$@"
'''
    for tool in ("mv", "rm"):
        (b.parent / "bin" / tool).write_text(guard)
        (b.parent / "bin" / tool).chmod(0o755)


def test_refresh_moves_nothing_on_the_host(tmp_bundle):
    """A docker-group user cannot rename or delete root-owned build
    directories; setup.sh must not try."""
    run_setup(tmp_bundle)
    host_tool_guards(tmp_bundle)
    run_setup(tmp_bundle, "--refresh")
    r = run_setup(tmp_bundle, "--refresh")
    assert "touched" not in r.stderr
    assert (tmp_bundle / "data/previous/segments.csv").exists()


def test_interrupted_swap_resumes_and_keeps_the_old_build(tmp_bundle):
    run_setup(tmp_bundle)
    (tmp_bundle / "data/segments.csv").write_text("old build")
    r = run_setup(tmp_bundle, "--refresh", check=False, extra_env={"FAKE_SWAP_CRASH_AFTER": "3"})
    assert r.returncode != 0
    assert (tmp_bundle / "data/.swap-in-progress").exists()
    # A plain run does not build on top of a half-done swap.
    r = run_setup(tmp_bundle, check=False)
    assert r.returncode != 0 and "--refresh" in r.stderr
    clear_log(tmp_bundle)
    r = run_setup(tmp_bundle, "--refresh")
    assert stages_run(tmp_bundle) == []  # nothing rebuilt: the swap is finished
    assert "interrupted" in r.stdout
    assert (tmp_bundle / "data/previous/segments.csv").read_text() == "old build"
    assert (tmp_bundle / "data/segments.csv").read_text() == "x"
    assert not (tmp_bundle / "data/next").exists()
    assert not (tmp_bundle / "data/.swap-in-progress").exists()
    assert "SITE_ADDRESS=nav.example.org" in (tmp_bundle / ".env").read_text()


def test_env_belongs_to_the_invoking_user(tmp_bundle):
    """`sudo ./setup.sh` must not leave a root-only .env that the host's
    docker-group user then cannot read with `docker compose up`."""
    if os.geteuid() != 0:
        pytest.skip("needs root to chown")
    run_setup(tmp_bundle, extra_env={"SUDO_UID": "12345", "SUDO_GID": "12346"})
    st = (tmp_bundle / ".env").stat()
    assert (st.st_uid, st.st_gid) == (12345, 12346)
    assert st.st_mode & 0o777 == 0o600


def test_heap_sizes_reach_setup_stages(tmp_bundle):
    run_setup(tmp_bundle, extra_env={"FAKE_HEAPS": "TILES_HEAP=7g\nPHOTON_HEAP=2g\nPHOTON_IMPORT_HEAP=5g\n"})
    calls, envs = docker_calls(tmp_bundle), docker_envs(tmp_bundle)
    tiles = next(i for i, c in enumerate(calls) if "run" in c and "tiles" in c)
    imp = next(i for i, c in enumerate(calls) if "photon-import" in c)
    assert envs[tiles]["TILES_HEAP"] == "7g"
    assert envs[imp]["PHOTON_IMPORT_HEAP"] == "5g"


def test_warns_when_config_with_key_is_readable_by_others(tmp_bundle):
    cfg = tmp_bundle / "private-nav.toml"
    cfg.chmod(0o644)
    r = run_setup(tmp_bundle)
    assert "chmod 600" in r.stderr
    cfg.chmod(0o600)
    clear_log(tmp_bundle)
    r = run_setup(tmp_bundle)
    assert "chmod 600" not in r.stderr


def test_nominatim_failure_message_and_cleanup(tmp_bundle):
    r = run_setup(tmp_bundle, check=False, extra_env={"FAKE_NOMINATIM": "dies"})
    assert r.returncode != 0
    assert "docker compose --profile setup up nominatim" in r.stderr
    assert "logs nominatim" not in r.stderr
    calls = docker_calls(tmp_bundle)
    up = max(i for i, c in enumerate(calls) if "up" in c and "nominatim" in c)
    assert any("rm" in c and "nominatim" in c for c in calls[up:])


def test_ctrl_c_during_search_stops_nominatim(tmp_bundle):
    import signal
    import time

    env = dict(os.environ, PATH=f"{tmp_bundle.parent / 'bin'}:{os.environ['PATH']}",
               FAKE_DOCKER_LOG=str(tmp_bundle / "docker.log"), SETUP_POLL_SECONDS="1",
               FAKE_NOMINATIM="never-ready")
    env.pop("SETUP_DATA", None)
    p = subprocess.Popen(["bash", str(tmp_bundle / "setup.sh")], cwd=tmp_bundle, env=env,
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    end = time.time() + 30
    while not any("up" in c and "nominatim" in c for c in docker_calls(tmp_bundle)):
        assert time.time() < end and p.poll() is None, "search stage never started"
        time.sleep(0.1)
    time.sleep(0.5)
    p.send_signal(signal.SIGINT)
    p.communicate(timeout=30)
    assert p.returncode != 0
    calls = docker_calls(tmp_bundle)
    up = max(i for i, c in enumerate(calls) if "up" in c and "nominatim" in c)
    after = calls[up + 1:]
    assert any("rm" in c and "nominatim" in c for c in after), after
    assert any(c[:2] == ["volume", "rm"] for c in after), after
    assert not (tmp_bundle / "data/.done-search").exists()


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


FAKE_MIRROR = r'''#!/usr/bin/env bash
# Fake tools/mirror-packs.sh: logs its arguments and writes the default catalog layout, signed "good" unless
# FAKE_MIRROR_BADSIG names a file to sign "bad".
set -euo pipefail
echo "$*" >> "$FAKE_MIRROR_LOG"
[ -z "${FAKE_MIRROR_FAIL:-}" ] || exit 1
mkdir -p "$2/packs" "$2/pack-georgia-2027-01-02"
echo '{"format": 1}' > "$2/packs/catalog.json"
echo '{"format": 1}' > "$2/pack-georgia-2027-01-02/manifest.json"
for f in packs/catalog.json pack-georgia-2027-01-02/manifest.json; do
    if [ "${FAKE_MIRROR_BADSIG:-}" = "$f" ]; then echo bad > "$2/$f.sig"; else echo good > "$2/$f.sig"; fi
done
'''

# Fake tools/pack-key.sh: "verify <pub.json> <file>" passes when <file>.sig says "good"; logs what it checked.
FAKE_PACK_KEY = r'''#!/usr/bin/env bash
set -euo pipefail
[ "$1" = verify ] || exit 2
echo "$2 $3" >> "$FAKE_MIRROR_LOG.verify"
[ "$(cat "$3.sig")" = good ]
'''

# A key file in the real format (the bundled one is a placeholder until the owner's key exists).
REAL_LOOKING_KEY = '{"key_id": "pn-t", "public_key": "' + "A" * 43 + '="}'


def fake_mirror_tool(b):
    tools = b.parent / "tools"
    tools.mkdir(exist_ok=True)
    (tools / "mirror-packs.sh").write_text(FAKE_MIRROR)
    (tools / "mirror-packs.sh").chmod(0o755)
    (tools / "pack-key.sh").write_text(FAKE_PACK_KEY)
    (tools / "pack-key.sh").chmod(0o755)
    (b.parent / "pack-pub.json").write_text(REAL_LOOKING_KEY)
    return b / "mirror.log"


def mirror_env(b, log):
    return {"FAKE_MIRROR_LOG": str(log), "FAKE_HEAPS": "PACK_MIRROR=1\n", "PN_PACK_PUBKEY": str(b.parent / "pack-pub.json")}


def test_pack_mirror_off_by_default(tmp_bundle):
    log = fake_mirror_tool(tmp_bundle)
    run_setup(tmp_bundle, extra_env={"FAKE_MIRROR_LOG": str(log)})
    assert not log.exists()
    assert (tmp_bundle / "pack-mirror").is_dir() and not any((tmp_bundle / "pack-mirror").iterdir())


def test_pack_mirror_runs_when_on(tmp_bundle):
    log = fake_mirror_tool(tmp_bundle)
    env = mirror_env(tmp_bundle, log)
    r = run_setup(tmp_bundle, extra_env=env)
    assert "pack mirror" in r.stdout
    assert log.read_text().split() == ["https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json", "pack-mirror.new"]
    assert (tmp_bundle / "pack-mirror/packs/catalog.json").exists()
    assert not (tmp_bundle / "pack-mirror.new").exists()
    # Every run copies it again (finished stages are skipped, the mirror is not), so a cron job keeps it current.
    run_setup(tmp_bundle, extra_env=env)
    assert len(log.read_text().splitlines()) == 2
    # A failed copy keeps the old mirror.
    r = run_setup(tmp_bundle, check=False, extra_env=env | {"FAKE_MIRROR_FAIL": "1"})
    assert r.returncode != 0 and "mirror" in r.stderr
    assert (tmp_bundle / "pack-mirror/packs/catalog.json").exists()
    # Turned off again (a config edit, so the config stages run again): the copy is removed, nothing stale is served.
    with open(tmp_bundle / "private-nav.toml", "a") as f:
        f.write("# pack_mirror turned off\n")
    run_setup(tmp_bundle, extra_env={"FAKE_MIRROR_LOG": str(log)})
    assert not any((tmp_bundle / "pack-mirror").iterdir())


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


def test_pack_mirror_reverifies_signatures(tmp_bundle):
    # The copy's catalog and every manifest are checked against the pack signing key before it replaces the old one.
    log = fake_mirror_tool(tmp_bundle)
    env = mirror_env(tmp_bundle, log)
    run_setup(tmp_bundle, extra_env=env)
    checked = sorted(l.split()[1].split("pack-mirror.new/")[1] for l in (tmp_bundle / "mirror.log.verify").read_text().splitlines())
    assert checked == ["pack-georgia-2027-01-02/manifest.json", "packs/catalog.json"]
    for bad in ("packs/catalog.json", "pack-georgia-2027-01-02/manifest.json"):
        r = run_setup(tmp_bundle, check=False, extra_env=env | {"FAKE_MIRROR_BADSIG": bad})
        assert r.returncode != 0 and "does not verify" in r.stderr, r.stderr
        assert (tmp_bundle / "pack-mirror/packs/catalog.json.sig").read_text().strip() == "good"
        assert not (tmp_bundle / "pack-mirror.new").exists()


def test_pack_mirror_needs_the_signing_key(tmp_bundle):
    # With the bundled placeholder key nothing can be checked: the mirror is refused, not copied unchecked.
    log = fake_mirror_tool(tmp_bundle)
    (tmp_bundle.parent / "pack-pub.json").write_text('{"key_id": "placeholder", "public_key": ""}')
    r = run_setup(tmp_bundle, check=False, extra_env=mirror_env(tmp_bundle, log))
    assert r.returncode != 0 and "signing key" in r.stderr
    assert not log.exists()
    # Refused with the config, before any long build stage runs (P5 re-review Minor 3).
    assert stages_run(tmp_bundle) == ["prepare"]


def fake_openssl(b, version):
    tool = b.parent / "bin/openssl"
    tool.write_text(f"#!/bin/sh\necho '{version}'\n")
    tool.chmod(0o755)


def test_pack_mirror_needs_openssl_3_up_front(tmp_bundle):
    # The mirror's signature check needs OpenSSL 3: an older one is named before anything is built.
    log = fake_mirror_tool(tmp_bundle)
    fake_openssl(tmp_bundle, "OpenSSL 1.1.1w  11 Sep 2023")
    r = run_setup(tmp_bundle, check=False, extra_env=mirror_env(tmp_bundle, log))
    assert r.returncode != 0 and "OpenSSL 3" in r.stderr, r.stderr
    assert stages_run(tmp_bundle) == ["prepare"]
    assert not log.exists()


def test_pack_mirror_openssl_not_needed_when_off(tmp_bundle):
    fake_openssl(tmp_bundle, "OpenSSL 1.1.1w  11 Sep 2023")
    run_setup(tmp_bundle)


def test_pack_mirror_check_failure_is_not_called_tampering(tmp_bundle):
    # pack-key.sh exits 2 when it can't check at all (its own error): that is said as such, not "does not verify".
    log = fake_mirror_tool(tmp_bundle)
    tool = tmp_bundle.parent / "tools/pack-key.sh"
    tool.write_text("#!/usr/bin/env bash\necho 'pack-key: needs OpenSSL 3 or newer (found: LibreSSL 3.3.6)' >&2\nexit 2\n")
    r = run_setup(tmp_bundle, check=False, extra_env=mirror_env(tmp_bundle, log))
    assert r.returncode != 0
    assert "does not verify" not in r.stderr and "needs OpenSSL 3 or newer" in r.stderr, r.stderr
    assert not (tmp_bundle / "pack-mirror.new").exists()
