"""Tiles (PMTiles, stub or Planetiler) and the pack's local style (plan Task 30, spec §7.5)."""

import gzip
import io
import json
import os
import re
import subprocess
import sys
import tarfile

import pytest
from pmtiles.reader import MmapSource, Reader
from pmtiles.tile import Compression, TileType

from conftest import BUNDLE, FIX
from packfixtures import mini_assets_zip
from privatenav_setup.pack import style as pstyle
from privatenav_setup.pack import tiles as ptiles
from privatenav_setup.pack.extract import buffered_area, write_poly


@pytest.fixture
def area_poly(tmp_path):
    p = tmp_path / "area.poly"
    write_poly(buffered_area((FIX / "sample.poly").read_text(), 1), p)
    return p


def test_stub_pmtiles_header(tmp_path, area_poly):
    out = tmp_path / "tiles.pmtiles"
    ptiles.build_tiles(FIX / "sample.osm", area_poly, out, stub=True)
    raw = out.read_bytes()
    assert raw[:7] == b"PMTiles" and raw[7] == 3
    with open(out, "rb") as f:
        r = Reader(MmapSource(f))
        h = r.header()
        assert h["tile_type"] == TileType.MVT and h["tile_compression"] == Compression.GZIP
        assert (h["min_zoom"], h["max_zoom"]) == (0, 0)
        assert -84.42 < h["min_lon_e7"] / 1e7 < -84.40 and 33.77 < h["max_lat_e7"] / 1e7 < 33.79
        tile = gzip.decompress(r.get(0, 0, 0))
        assert tile == ptiles.EMPTY_EARTH_MVT
        assert b"earth" in tile
        assert r.metadata()["vector_layers"][0]["id"] == "earth"
    again = tmp_path / "again.pmtiles"
    ptiles.build_tiles(FIX / "sample.osm", area_poly, again, stub=True)
    assert again.read_bytes() == raw


def test_real_command_line(tmp_path, area_poly):
    log = tmp_path / "args.json"
    fake = tmp_path / "fake_planetiler.py"
    fake.write_text(
        "import json, sys\n"
        f"json.dump(sys.argv[1:], open({str(log)!r}, 'w'))\n"
        "out = [a.split('=', 1)[1] for a in sys.argv if a.startswith('--output=')][0]\n"
        "open(out, 'wb').write(b'PMTiles\\x03fake')\n"
    )
    out = tmp_path / "t.pmtiles"
    ptiles.build_tiles(FIX / "sample.osm", area_poly, out, stub=False, planetiler_cmd=[sys.executable, str(fake)])
    args = json.loads(log.read_text())
    assert f"--osm_path={FIX / 'sample.osm'}" in args
    assert f"--polygon={area_poly}" in args
    assert "--download" in args and f"--output={out}" in args
    assert out.read_bytes().startswith(b"PMTiles")
    assert ptiles.default_command("2g", "/opt/basemap.jar") == ["java", "-Xmx2g", "-jar", "/opt/basemap.jar"]


def test_real_command_must_write_output(tmp_path, area_poly):
    with pytest.raises(ptiles.TilesError):
        ptiles.build_tiles(FIX / "sample.osm", area_poly, tmp_path / "t.pmtiles", stub=False, planetiler_cmd=["true"])


@pytest.fixture
def style_tar(tmp_path):
    z = tmp_path / "assets.zip"
    tree = mini_assets_zip(z)
    out = tmp_path / "style"
    pstyle.write_style(BUNDLE / "www-template/style.json", z, out, tree_sha256=tree)
    return out / "style.tar"


def _members(tar_path):
    with tarfile.open(tar_path) as t:
        return {m.name: (m, t.extractfile(m).read() if m.isfile() else None) for m in t.getmembers()}


def test_style_has_only_placeholders(style_tar):
    m = _members(style_tar)
    text = m["style.json"][1].decode()
    assert "http" not in text.lower()
    s = json.loads(text)
    assert s["glyphs"] == "{glyphs}/{fontstack}/{range}.pbf"
    assert s["sprite"] == "{sprite}"
    assert [src["url"] for src in s["sources"].values()] == ["pmtiles://{tiles}"]
    assert "{ASSETS_URL}" not in text and "{TILES_URL}" not in text
    assert "OpenStreetMap" in s["sources"]["protomaps"]["attribution"]


def test_font_subset_ranges(style_tar):
    names = set(_members(style_tar))
    fonts = sorted(n for n in names if n.startswith("fonts/") and n.endswith(".pbf"))
    stacks = {n.split("/")[1] for n in fonts}
    template = (BUNDLE / "www-template/style.json").read_text()
    assert stacks and all(s in template for s in stacks)
    assert "Noto Sans Bold" not in stacks  # in the zip, not used by the template
    for s in stacks:
        assert {n.split("/")[2] for n in fonts if n.split("/")[1] == s} == {f"{r}.pbf" for r in pstyle.FONT_RANGES}
    assert "fonts/OFL.txt" in names


def test_sprites(style_tar):
    m = _members(style_tar)
    for name in ("sprite.json", "sprite.png", "sprite@2x.json", "sprite@2x.png"):
        assert f"sprites/{name}" in m
    assert b"light" in m["sprites/sprite.png"][1]  # the light sprite, as the template uses
    assert not any("dark" in n for n in m)


KOTLIN_ENTRY_SEGMENT = re.compile(r"[A-Za-z0-9_](?:[A-Za-z0-9._ @-]{0,98}[A-Za-z0-9._-])?")


def test_style_tar_safe_names(style_tar):
    raw = style_tar.read_bytes()
    with tarfile.open(style_tar) as t:
        for m in t.getmembers():
            assert m.isfile() or m.isdir()
            assert not m.name.startswith("/") and ".." not in m.name.split("/") and "\\" not in m.name
            # the app's rule for archive entries (PackFormat.safeEntryName in android/core)
            assert all(KOTLIN_ENTRY_SEGMENT.fullmatch(part) for part in m.name.rstrip("/").split("/")), m.name
            assert m.mtime == 0 and m.uid == 0 and m.gid == 0 and m.uname == "" and m.gname == ""
    # plain ustar headers: no pax or GNU long names
    assert raw[257:263] == b"ustar\x00"
    assert b"PaxHeader" not in raw and b"././@LongLink" not in raw


def test_style_reproducible(tmp_path):
    z = tmp_path / "assets.zip"
    tree = mini_assets_zip(z)
    for d in ("a", "b"):
        pstyle.write_style(BUNDLE / "www-template/style.json", z, tmp_path / d, tree_sha256=tree)
    assert (tmp_path / "a/style.tar").read_bytes() == (tmp_path / "b/style.tar").read_bytes()


def test_style_refuses_unpinned_assets(tmp_path):
    z = tmp_path / "assets.zip"
    mini_assets_zip(z)
    with pytest.raises(Exception, match="checksum"):
        pstyle.write_style(BUNDLE / "www-template/style.json", z, tmp_path / "s")  # the pinned tree by default


def test_build_sh_takes_polygon_and_output(tmp_path):
    import shutil

    assert shutil.which("shellcheck"), "shellcheck missing: pip install -r requirements.txt"
    sh = BUNDLE / "tiles/build.sh"
    subprocess.run(["shellcheck", str(sh)], check=True)
    text = sh.read_text()
    assert "POLYGON" in text and "OUTPUT" in text
    fake_bin = tmp_path / "bin"
    fake_bin.mkdir()
    log = tmp_path / "java-args"
    (fake_bin / "java").write_text(f'#!/bin/sh\nprintf "%s\\n" "$@" > {log}\nfor a; do case "$a" in --output=*) : > "${{a#--output=}}";; esac; done\n')
    (fake_bin / "java").chmod(0o755)
    data = tmp_path / "data"
    env = {**os.environ, "PATH": f"{fake_bin}:{os.environ['PATH']}", "STATE": "georgia", "DATA": str(data),
           "POLYGON": "/x/area.poly", "OUTPUT": str(tmp_path / "out/fixture.pmtiles")}
    subprocess.run(["sh", str(sh)], env=env, check=True)
    args = log.read_text().splitlines()
    assert "--polygon=/x/area.poly" in args
    assert (tmp_path / "out/fixture.pmtiles").exists()
    # Without them, the bundle's defaults are unchanged.
    env = {k: v for k, v in env.items() if k not in ("POLYGON", "OUTPUT")}
    subprocess.run(["sh", str(sh)], env=env, check=True)
    args = log.read_text().splitlines()
    assert not any(a.startswith("--polygon") for a in args)
    assert (data / "www/tiles/georgia.pmtiles").exists()
