"""Pack definitions and the pack CLI (plan Task 24)."""

import subprocess
import sys

import pytest

from conftest import FIX
from privatenav_setup.pack.definitions import PackDef, PackDefError, load


def test_load_georgia():
    d = load("georgia")
    assert isinstance(d, PackDef)
    assert (d.id, d.name, d.states) == ("georgia", "Georgia", ["georgia"])
    assert d.neighbors == ["alabama", "florida", "tennessee", "north-carolina", "south-carolina"]
    assert d.buffer_km == 25.0
    assert d.camera_alerts is True
    assert d.extract is None


def test_unknown_state_rejected(tmp_path):
    p = tmp_path / "bad.toml"
    p.write_text('id = "bad"\nname = "Bad"\nstates = ["atlantis"]\nneighbors = []\n')
    with pytest.raises(PackDefError, match="atlantis"):
        load(str(p))
    p.write_text('id = "bad"\nname = "Bad"\nstates = ["georgia"]\nneighbors = ["gondor"]\n')
    with pytest.raises(PackDefError, match="gondor"):
        load(str(p))


def test_bad_fields_rejected(tmp_path):
    p = tmp_path / "bad.toml"
    for body in (
        'id = "Bad Id"\nname = "x"\nstates = ["georgia"]\n',  # not a pack id
        'id = "x"\nname = ""\nstates = ["georgia"]\n',
        'id = "x"\nname = "x"\nstates = []\n',
        'id = "x"\nname = "x"\nstates = ["georgia"]\nbuffer_km = -1\n',
        'id = "x"\nname = "x"\nstates = ["georgia"]\ncolour = "red"\n',  # unknown key
    ):
        p.write_text(body)
        with pytest.raises(PackDefError):
            load(str(p))
    with pytest.raises(PackDefError):
        load("no-such-definition")


def test_fixture_def_points_at_sample():
    d = load(str(FIX / "pack-fixture.toml"))
    assert d.id == "fixture"
    assert d.extract == FIX / "sample.osm"
    assert d.extract.is_file()
    assert d.poly == FIX / "sample.poly"
    assert all(p.is_file() for p in d.extra_extracts)


def test_cli_help_lists_build():
    r = subprocess.run([sys.executable, "-m", "privatenav_setup.pack", "--help"], capture_output=True, text=True)
    assert r.returncode == 0
    assert "build" in r.stdout
    r = subprocess.run([sys.executable, "-m", "privatenav_setup.pack", "build", "--help"], capture_output=True, text=True)
    assert r.returncode == 0
    for flag in ("--definition", "--out", "--work", "--tiles-stub", "--version"):
        assert flag in r.stdout


def test_fixture_by_name():
    # The phase gate runs `build --definition fixture`: in a checkout that is the test fixture definition.
    assert load("fixture") == load(str(FIX / "pack-fixture.toml"))
