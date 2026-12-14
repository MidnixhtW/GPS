"""Pack definitions: which states a pack holds and how it is cut (plan Task 24, spec §6.3)."""

from __future__ import annotations

import re
import tomllib
from dataclasses import dataclass, field
from pathlib import Path

from ..states import US_STATES

DEFINITIONS = Path(__file__).resolve().parent / "definitions"
# `--definition fixture` in a checkout: the test fixture pack (local files, never downloaded).
FIXTURE_REL = "bundle/tests/fixtures/pack-fixture.toml"
_ID = re.compile(r"^[a-z0-9][a-z0-9-]{0,63}$")  # manifest.schema.json packId
_KEYS = {"id", "name", "states", "neighbors", "buffer_km", "camera_alerts", "extract", "extra_extracts", "poly"}


class PackDefError(Exception):
    pass


@dataclass
class PackDef:
    id: str
    name: str
    states: list[str]
    neighbors: list[str]
    buffer_km: float = 25.0
    camera_alerts: bool = False
    # Fixture only: local .osm/.pbf files used instead of the Geofabrik download, and the boundary to buffer.
    extract: Path | None = None
    extra_extracts: list[Path] = field(default_factory=list)
    poly: Path | None = None


def _path(base: Path, v) -> Path:
    if not isinstance(v, str) or not v:
        raise PackDefError(f"not a path: {v!r}")
    return (base / v).resolve()


def load(name_or_path: str) -> PackDef:
    """A definition by name (definitions/<name>.toml, shipped with the package) or by path to a TOML file."""
    p = Path(name_or_path)
    if not (p.suffix == ".toml" or p.is_file()):
        if not _ID.match(name_or_path):
            raise PackDefError(f"no pack definition named {name_or_path!r}")
        p = DEFINITIONS / f"{name_or_path}.toml"
        if name_or_path == "fixture" and not p.is_file():
            from . import checkout_file

            p = checkout_file(FIXTURE_REL) or p
    if not p.is_file():
        raise PackDefError(f"no pack definition {name_or_path!r}")
    try:
        raw = tomllib.loads(p.read_text())
    except tomllib.TOMLDecodeError as e:
        raise PackDefError(f"{p}: {e}") from None
    unknown = set(raw) - _KEYS
    if unknown:
        raise PackDefError(f"{p}: unknown keys {sorted(unknown)}")
    pid, name = raw.get("id"), raw.get("name")
    if not isinstance(pid, str) or not _ID.match(pid):
        raise PackDefError(f"{p}: id must be lowercase letters, digits and dashes")
    if not isinstance(name, str) or not name.strip():
        raise PackDefError(f"{p}: name is empty")
    states, neighbors = raw.get("states"), raw.get("neighbors", [])
    if not isinstance(states, list) or not states:
        raise PackDefError(f"{p}: states must list at least one state")
    if not isinstance(neighbors, list):
        raise PackDefError(f"{p}: neighbors must be a list")
    for s in states + neighbors:
        if s not in US_STATES:
            raise PackDefError(f"{p}: {s!r} is not a US state as Geofabrik names it")
    buffer_km = raw.get("buffer_km", 25.0)
    if isinstance(buffer_km, bool) or not isinstance(buffer_km, (int, float)) or not 0 < buffer_km <= 200:
        raise PackDefError(f"{p}: buffer_km must be a number of km between 0 and 200")
    cams = raw.get("camera_alerts", False)
    if not isinstance(cams, bool):
        raise PackDefError(f"{p}: camera_alerts must be true or false")
    base = p.resolve().parent
    extract = _path(base, raw["extract"]) if "extract" in raw else None
    extras = raw.get("extra_extracts", [])
    if not isinstance(extras, list) or (extras and extract is None):
        raise PackDefError(f"{p}: extra_extracts needs extract")
    return PackDef(
        id=pid, name=name, states=list(states), neighbors=list(neighbors), buffer_km=float(buffer_km),
        camera_alerts=cams, extract=extract, extra_extracts=[_path(base, e) for e in extras],
        poly=_path(base, raw["poly"]) if "poly" in raw else None,
    )
