"""The pack workflow (plan Task 34): lints clean, only drafts releases, pins every action, and uses no secret but
GITHUB_TOKEN. It never signs and never publishes; the owner does both offline (tools/README.md)."""
import hashlib
import re
import shutil
import subprocess
import tarfile
import urllib.request
from pathlib import Path

import pytest
import yaml

REPO = Path(__file__).resolve().parents[2]
WORKFLOW = REPO / ".github" / "workflows" / "packs.yml"
CACHE = Path(__file__).resolve().parent / ".cache"

ACTIONLINT_VERSION = "1.7.12"
ACTIONLINT_URL = (f"https://github.com/rhysd/actionlint/releases/download/v{ACTIONLINT_VERSION}/"
                  f"actionlint_{ACTIONLINT_VERSION}_linux_amd64.tar.gz")
ACTIONLINT_SHA256 = "8aca8db96f1b94770f1b0d72b6dddcb1ebb8123cb3712530b08cc387b349a3d8"


def _workflow() -> dict:
    return yaml.safe_load(WORKFLOW.read_text())


def _on(w: dict) -> dict:
    # PyYAML reads the bare key `on` as the boolean True.
    return w.get("on", w.get(True))


def _actionlint() -> str | None:
    found = shutil.which("actionlint")
    if found:
        return found
    exe = CACHE / f"actionlint-{ACTIONLINT_VERSION}"
    if exe.exists():
        return str(exe)
    try:
        data = urllib.request.urlopen(ACTIONLINT_URL, timeout=60).read()
    except OSError:
        return None
    if hashlib.sha256(data).hexdigest() != ACTIONLINT_SHA256:
        pytest.fail("actionlint download does not match its pinned checksum")
    CACHE.mkdir(exist_ok=True)
    tgz = CACHE / "actionlint.tar.gz"
    tgz.write_bytes(data)
    with tarfile.open(tgz) as t:
        member = t.extractfile("actionlint")
        exe.write_bytes(member.read())
    exe.chmod(0o755)
    tgz.unlink()
    return str(exe)


def test_actionlint():
    exe = _actionlint()
    if exe is None:
        pytest.skip("actionlint is not installed and could not be downloaded")
    shellcheck = shutil.which("shellcheck")
    args = [exe, "-shellcheck", shellcheck or "", str(WORKFLOW)]
    r = subprocess.run(args, capture_output=True, text=True, cwd=REPO)
    assert r.returncode == 0, r.stdout + r.stderr


def test_triggers():
    on = _on(_workflow())
    crons = {s["cron"] for s in on["schedule"]}
    assert {"23 4 * * 1", "17 3 2 * *"} <= crons
    assert on["workflow_dispatch"]["inputs"]["definition"]["default"] == "georgia"
    for event in ("push", "pull_request"):
        paths = on[event]["paths"]
        for p in ("bundle/builder/**", "packs/**", "tools/pack-*", ".github/workflows/packs.yml"):
            assert p in paths, (event, p)


def test_jobs():
    jobs = _workflow()["jobs"]
    assert set(jobs) == {"fixture", "fixture-real-tiles", "build"}
    fixture = "\n".join(s.get("run", "") for s in jobs["fixture"]["steps"])
    assert "--tiles-stub" in fixture and "pytest" in fixture and "osmium-tool" in fixture
    real = "\n".join(s.get("run", "") for s in jobs["fixture-real-tiles"]["steps"])
    assert "--tiles-stub" not in real and "addressed_tiles_count" in real
    # The basemap profile comes from the commit bundle/tiles pins, not a branch.
    assert "BASEMAPS_COMMIT" in real
    # Only the owner's repository runs the real build; forks skip it.
    assert "github.repository ==" in jobs["build"]["if"]


def test_build_job_only_drafts():
    w = _workflow()
    assert w["permissions"] == {"contents": "read"}
    for name, job in w["jobs"].items():
        if name != "build":
            assert job.get("permissions") in (None, {"contents": "read"}), name
    build = w["jobs"]["build"]
    assert build["permissions"] == {"contents": "write"}
    text = WORKFLOW.read_text()
    creates = [line for line in text.splitlines() if "gh release create" in line]
    assert len(creates) == 1 and "--draft" in creates[0]
    for forbidden in ("gh release edit", "--draft=false", "gh release upload", "pack-key.sh sign\"",
                      "openssl pkeyutl", "gh api"):
        assert forbidden not in text, forbidden
    # No step signs anything: signing is the owner's, offline.
    for step in build["steps"]:
        run = step.get("run", "")
        assert "pkeyutl" not in run and not re.search(r"pack-key\.sh\s+(new|sign)", run.split("##")[0]), step
    assert "Owner: sign manifest.json and publish (tools/README.md)" in text


def test_actions_pinned_by_sha():
    uses = re.findall(r"^\s*-?\s*uses:\s*(\S+)(.*)$", WORKFLOW.read_text(), re.M)
    assert uses
    for ref, rest in uses:
        assert re.fullmatch(r"[\w.-]+/[\w./-]+@[0-9a-f]{40}", ref), ref
        assert re.search(r"#\s*v\d", rest), f"{ref}: add the tag as a comment"


def test_no_secrets_used_except_github_token():
    found = set(re.findall(r"secrets\.([A-Za-z_][A-Za-z0-9_]*)", WORKFLOW.read_text()))
    assert found <= {"GITHUB_TOKEN"}, found


def _steps():
    for name, job in _workflow()["jobs"].items():
        for step in job["steps"]:
            yield name, step


def test_builder_installed_editable():
    """Review I2: a plain `pip install ./bundle/builder` puts the package outside the checkout, where the default
    style template and `--definition fixture` are not next to it. Every job installs it editable."""
    installs = [(n, s["run"]) for n, s in _steps() if "pip install" in s.get("run", "")]
    assert installs
    for name, run in installs:
        if "bundle/builder" in run:
            assert re.search(r"pip install (-q )?-e \./bundle/builder", run), (name, run)
        else:
            assert "-r requirements.txt" in run, (name, run)  # requirements.txt has `-e ../builder`


def test_checkouts_do_not_persist_credentials():
    checkouts = [(n, s) for n, s in _steps() if s.get("uses", "").startswith("actions/checkout@")]
    assert len(checkouts) == 3
    for name, s in checkouts:
        assert s.get("with", {}).get("persist-credentials") is False, name


def test_draft_targets_the_built_commit():
    line = next(l for l in WORKFLOW.read_text().splitlines() if "gh release create" in l)
    run = next(s["run"] for _, s in _steps() if "gh release create" in s.get("run", ""))
    assert '--target "$GITHUB_SHA"' in run, line


def test_paths_cover_pack_readers_and_tests():
    on = _on(_workflow())
    for event in ("push", "pull_request"):
        for p in ("android/**", "bundle/tests/**"):
            assert p in on[event]["paths"], (event, p)


def test_planetiler_heap_fits_the_runner():
    """Review M1: the hosted runner has 16 GB; Planetiler gets 6 GB and runs before the Python stages fill memory."""
    build = "\n".join(s.get("run", "") for _, s in _steps())
    heaps = re.findall(r"--tiles-heap (\d+)g", build)
    assert heaps and all(int(h) <= 6 for h in heaps), heaps
