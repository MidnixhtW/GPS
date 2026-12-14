"""Refresh swap: data/next becomes data, the old build moves to
data/previous. Runs as root in the builder container (setup.sh runs
`builder swap`), so it works whoever owns the build directories.

Every step is a rename inside data/, and a marker file records the phase, so
an interrupted swap resumes where it stopped and no build is ever deleted
half-way: the previous build (two refreshes old) is deleted only before the
marker is written, when the current build is still complete in data/."""

from __future__ import annotations

import os
import shutil
from pathlib import Path

MARKER = ".swap-in-progress"
_MARKER_TMP = MARKER + ".tmp"
_SKIP = {"next", "previous", MARKER, _MARKER_TMP}


class SwapError(Exception):
    """The swap cannot go on safely; the message says what to do."""


def _rename(src: Path, dst: Path) -> None:
    os.rename(src, dst)


def _set_phase(data: Path, phase: str) -> None:
    tmp = data / _MARKER_TMP
    tmp.write_text(phase + "\n")
    os.replace(tmp, data / MARKER)


def _move_all(src_dir: Path, dst_dir: Path, skip: set[str]) -> None:
    for item in sorted(src_dir.iterdir()):
        if item.name in skip:
            continue
        dst = dst_dir / item.name
        if dst.exists() or dst.is_symlink():
            raise SwapError(
                f"{item.name} is in both {src_dir.name}/ and {dst_dir.name}/ during a swap; "
                "something else changed data/. Check both copies, remove the wrong one, "
                "then run ./setup.sh --refresh again"
            )
        _rename(item, dst)


def swap(data: Path) -> str:
    """Swap data/next into data. Returns "done", or "resumed" when it
    finished a swap that was interrupted before."""
    data = Path(data)
    marker, nxt, prev = data / MARKER, data / "next", data / "previous"
    resumed = marker.exists()
    if not resumed:
        if not (nxt / ".done-finalize").exists():
            raise SwapError("data/next: the new build is not finished; run ./setup.sh --refresh")
        if prev.exists() or prev.is_symlink():
            shutil.rmtree(prev)
        prev.mkdir()
        _set_phase(data, "old-out")
    phase = marker.read_text().strip()
    if phase == "old-out":
        _move_all(data, prev, _SKIP)
        _set_phase(data, "new-in")
        phase = "new-in"
    if phase != "new-in":
        raise SwapError(f"data/{MARKER}: unknown phase {phase!r}")
    if nxt.exists():
        _move_all(nxt, data, set())
        nxt.rmdir()
    marker.unlink()
    return "resumed" if resumed else "done"
