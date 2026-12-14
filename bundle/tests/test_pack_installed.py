"""The pack CLI from a non-editable install (P4 review I2), as the CI `build` and `fixture-real-tiles` jobs could
run it: the package lives outside the checkout, and the defaults (style template, `--definition fixture`) must
still be found from the checkout the command runs in, or fail at once with a clear message."""
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

from conftest import REPO
from packfixtures import mini_assets_zip


@pytest.fixture(scope="module")
def site(tmp_path_factory) -> Path:
    root = tmp_path_factory.mktemp("installed")
    target = root / "site"
    # A copy, so the build leaves no build/ folder in the checkout.
    src = shutil.copytree(REPO / "bundle/builder", root / "builder",
                          ignore=shutil.ignore_patterns("build", "*.egg-info", "__pycache__"))
    r = subprocess.run([sys.executable, "-m", "pip", "install", "-q", "--no-deps",
                        "--target", str(target), str(src)], capture_output=True, text=True)
    if r.returncode != 0:
        pytest.skip(f"cannot install the builder here: {r.stderr[-500:]}")
    return target


def _run(site: Path, cwd: Path, *args: str) -> subprocess.CompletedProcess:
    env = {"PYTHONPATH": str(site), "PATH": str(Path(sys.executable).parent) + ":/usr/bin:/bin", "HOME": str(cwd)}
    return subprocess.run([sys.executable, "-m", "privatenav_setup.pack", *args], cwd=cwd, env=env,
                          capture_output=True, text=True, timeout=600)


def test_installed_copy_is_used(site):
    env = {"PYTHONPATH": str(site)}
    r = subprocess.run([sys.executable, "-c", "import privatenav_setup; print(privatenav_setup.__file__)"],
                       capture_output=True, text=True, env=env, cwd="/", check=True)
    assert r.stdout.startswith(str(site)), r.stdout


def test_fixture_builds_from_checkout(site, tmp_path):
    zpath = tmp_path / "assets.zip"
    tree = mini_assets_zip(zpath)
    r = _run(site, REPO, "build", "--definition", "fixture", "--out", str(tmp_path / "dist"), "--work",
             str(tmp_path / "work"), "--tiles-stub", "--assets-zip", str(zpath), "--assets-tree-sha256", tree)
    assert r.returncode == 0, r.stdout[-2000:] + r.stderr[-2000:]
    assert (tmp_path / "dist/manifest.json").is_file()
    assert (tmp_path / "dist/fixture-style.tar.gz").is_file()
    # Planetiler (tiles) runs before routing, search and data fill the Python process (review M1).
    stages = [l.split()[1] for l in r.stdout.splitlines() if l.startswith("pack: ") and len(l.split()) >= 2]
    assert stages.index("tiles") < stages.index("routing") and stages.index("style") < stages.index("routing"), stages


def test_missing_template_fails_before_any_stage(site, tmp_path):
    r = _run(site, tmp_path, "build", "--definition", "georgia", "--out", str(tmp_path / "dist"), "--tiles-stub")
    assert r.returncode != 0
    assert "--template" in r.stderr
    assert "pack: sources" not in r.stdout  # nothing downloaded or built first
