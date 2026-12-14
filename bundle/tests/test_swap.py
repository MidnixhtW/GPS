"""The refresh swap (data/next becomes data, the old build goes to
data/previous). It runs as root inside the builder container, so a host that
runs Docker as a non-root user can still move root-owned build directories,
and it must survive being interrupted at any point without losing a build."""

import pytest

from privatenav_setup import swap as swap_mod
from privatenav_setup.swap import MARKER, SwapError, swap


def make_build(d, tag):
    (d / "valhalla").mkdir(parents=True)
    (d / "valhalla/traffic.tar").write_text(tag)
    (d / "www/tiles").mkdir(parents=True)
    (d / "www/tiles/style.json").write_text(tag)
    (d / "photon").mkdir()
    (d / "segments.csv").write_text(tag)
    (d / ".done-finalize").write_text("")
    (d / ".config-sha256").write_text(tag)


@pytest.fixture
def data(tmp_path):
    d = tmp_path / "data"
    make_build(d, "old")
    make_build(d / "next", "new")
    make_build(d / "previous", "older")
    return d


def assert_swapped(d):
    assert (d / "segments.csv").read_text() == "new"
    assert (d / "valhalla/traffic.tar").read_text() == "new"
    assert (d / ".config-sha256").read_text() == "new"
    assert (d / "previous/segments.csv").read_text() == "old"
    assert (d / "previous/www/tiles/style.json").read_text() == "old"
    assert (d / "previous/.done-finalize").exists()
    assert not (d / "next").exists() and not (d / MARKER).exists()
    assert not (d / "previous/previous").exists() and not (d / "previous/next").exists()


def test_swap(data):
    swap(data)
    assert_swapped(data)


def test_swap_needs_a_finished_build(data):
    (data / "next/.done-finalize").unlink()
    with pytest.raises(SwapError, match="not finished"):
        swap(data)
    assert (data / "segments.csv").read_text() == "old"
    assert (data / "previous/segments.csv").read_text() == "older"


class Crash(Exception):
    pass


@pytest.mark.parametrize("after", range(1, 14))
def test_interrupted_swap_resumes_without_losing_a_build(data, monkeypatch, after):
    """Crash after the n-th rename, then run again: the result is the same as
    an uninterrupted swap, and the old build is never deleted."""
    real = swap_mod._rename
    calls = {"n": 0}

    def flaky(src, dst):
        real(src, dst)
        calls["n"] += 1
        if calls["n"] == after:
            raise Crash

    monkeypatch.setattr(swap_mod, "_rename", flaky)
    try:
        swap(data)
    except Crash:
        pass
    monkeypatch.setattr(swap_mod, "_rename", real)
    # At every point the old build exists, in data/ or data/previous/.
    old = [p for p in (data / "segments.csv", data / "previous/segments.csv") if p.exists() and p.read_text() == "old"]
    assert old
    if (data / MARKER).exists():
        assert swap(data) == "resumed"
    assert_swapped(data)


def test_resume_state_reported(data, monkeypatch):
    real = swap_mod._rename

    def crash_once(src, dst):
        real(src, dst)
        raise Crash

    monkeypatch.setattr(swap_mod, "_rename", crash_once)
    with pytest.raises(Crash):
        swap(data)
    assert (data / MARKER).exists()
    monkeypatch.setattr(swap_mod, "_rename", real)
    assert swap(data) == "resumed"
    assert_swapped(data)


def test_swap_refuses_to_overwrite(data):
    """A name in both data/ and data/previous/ mid-swap means something else
    touched the directories: stop rather than overwrite either copy."""
    (data / MARKER).write_text("old-out\n")
    (data / "previous").mkdir(exist_ok=True)
    with pytest.raises(SwapError, match="both"):
        swap(data)
    assert (data / "segments.csv").read_text() == "old"


def test_cli_swap_needs_no_config(data):
    from privatenav_setup.__main__ import main

    assert main(["swap", "--config", "/nonexistent.toml", "--data", str(data)]) == 0
    assert_swapped(data)
