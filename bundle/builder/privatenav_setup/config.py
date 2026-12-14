"""The host's one config file (private-nav.toml), validated before anything
is downloaded."""

from __future__ import annotations

import difflib
import re
import tomllib
from dataclasses import dataclass, field
from pathlib import Path

from .states import US_STATES

FEED_KINDS = ("wzdx", "ibi511")
GEOFABRIK_US = "https://download.geofabrik.de/north-america/us"


class ConfigError(Exception):
    """A problem in private-nav.toml; the message names the field."""


@dataclass
class BundleConfig:
    state: str
    domain: str
    name: str
    acme_email: str | None = None
    extract_url: str | None = None
    feeds: list[dict] = field(default_factory=list)
    # Optional Java heap sizes: tiles_heap, photon_heap, photon_import_heap.
    memory: dict[str, str] = field(default_factory=dict)
    # Speed and red-light cameras in the place tiles. Off unless the host says
    # warning of cameras is legal where the server covers.
    camera_alerts: bool = False
    # Serve a copy of the pack catalog and its packs under /packs/ (spec §7.1); setup.sh copies them.
    pack_mirror: bool = False


MEMORY_KEYS = ("tiles_heap", "photon_heap", "photon_import_heap")
_HEAP = re.compile(r"[1-9][0-9]{0,5}[mMgG]")
_LABEL = re.compile(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
_EMAIL = re.compile(r"[^\s@]+@[^\s@]+\.[^\s@]+")
PLACEHOLDER_KEY = "your free 511GA developer key"


def _plain(value: str) -> bool:
    """No whitespace and no control characters (safe for .env and Caddy)."""
    return value.isprintable() and not any(c.isspace() for c in value)


def _check_domain(domain: str) -> str:
    if "://" in domain or "/" in domain:
        raise ConfigError(f"domain: give only the name, like nav.example.org (got {domain!r})")
    labels = domain.split(".")
    if len(domain) > 253 or not all(_LABEL.fullmatch(l) for l in labels):
        raise ConfigError(
            f"domain: {domain!r} is not a host name: use letters, digits, '-' and '.', "
            "no port, no spaces (like nav.example.org)"
        )
    return domain


def _check_memory(raw) -> dict[str, str]:
    if raw is None:
        return {}
    if not isinstance(raw, dict):
        raise ConfigError("memory: use a [memory] table")
    out = {}
    for key, value in raw.items():
        if key not in MEMORY_KEYS:
            raise ConfigError(f"memory: unknown key {key!r} (use {', '.join(MEMORY_KEYS)})")
        if not isinstance(value, str) or not _HEAP.fullmatch(value):
            raise ConfigError(f'memory: {key} must be a Java heap size like "4g" or "1500m"')
        out[key] = value
    return out


def _text(data: dict, key: str, required: bool) -> str | None:
    value = data.get(key)
    if value is None:
        if required:
            raise ConfigError(f"{key}: missing (add {key} = \"...\" to private-nav.toml)")
        return None
    if not isinstance(value, str):
        raise ConfigError(f"{key}: must be text in quotes")
    value = value.strip()
    if required and not value:
        raise ConfigError(f"{key}: must not be empty")
    return value or None


def _check_state(state: str) -> str:
    slug = state.strip().lower().replace(" ", "-")
    if slug not in US_STATES:
        close = difflib.get_close_matches(slug, sorted(US_STATES), n=3)
        hint = f"; did you mean {' or '.join(repr(c) for c in close)}?" if close else ""
        raise ConfigError(f"state: {state!r} is not a US state as Geofabrik names it{hint}")
    return slug


def _check_feeds(raw) -> list[dict]:
    if raw is None:
        return []
    if not isinstance(raw, list):
        raise ConfigError("feeds: use [[feeds]] tables")
    feeds, names = [], set()
    for i, f in enumerate(raw, 1):
        where = f"feeds #{i}"
        if not isinstance(f, dict):
            raise ConfigError(f"{where}: must be a [[feeds]] table")
        for key in ("kind", "name", "url"):
            if not isinstance(f.get(key), str) or not f[key].strip():
                raise ConfigError(f"{where}: {key} is missing")
        if f["kind"] not in FEED_KINDS:
            raise ConfigError(f"{where}: kind {f['kind']!r} is not one of {', '.join(FEED_KINDS)}")
        if f["name"] in names:
            raise ConfigError(f"{where}: name {f['name']!r} is used twice")
        names.add(f["name"])
        key = f.get("api_key")
        if key is not None and (not isinstance(key, str) or not key.strip()):
            raise ConfigError(f"{where}: api_key must be non-empty text")
        if key is not None and (key == PLACEHOLDER_KEY or "your" in key.lower() or not _plain(key)):
            raise ConfigError(
                f"{where}: api_key is still the example text (or has spaces); "
                "put your real developer key there, or remove the feed"
            )
        if key and not f["url"].startswith("https://"):
            raise ConfigError(f"{where}: url must start with https:// because the feed has an api_key")
        if f["kind"] == "ibi511" and not key:
            raise ConfigError(f"{where}: kind ibi511 needs an api_key")
        feeds.append({k: f[k] for k in ("kind", "name", "url", "api_key") if f.get(k)})
    return feeds


def load_bundle_config(path: Path) -> BundleConfig:
    try:
        data = tomllib.loads(Path(path).read_text())
    except FileNotFoundError:
        raise ConfigError(f"config file {path} not found (copy private-nav.example.toml)") from None
    except tomllib.TOMLDecodeError as e:
        raise ConfigError(f"config file {path} is not valid TOML: {e}") from None
    state = _check_state(_text(data, "state", True))
    domain = _check_domain(_text(data, "domain", True))
    name = _text(data, "name", True)
    acme_email = _text(data, "acme_email", False)
    if acme_email is not None and not (_plain(acme_email) and _EMAIL.fullmatch(acme_email)):
        raise ConfigError(f"acme_email: {acme_email!r} is not an email address")
    extract_url = _text(data, "extract_url", False)
    if extract_url and not extract_url.startswith("https://"):
        raise ConfigError("extract_url: must start with https://")
    camera_alerts = data.get("camera_alerts", False)
    if not isinstance(camera_alerts, bool):
        raise ConfigError("camera_alerts: must be true or false")
    pack_mirror = data.get("pack_mirror", False)
    if not isinstance(pack_mirror, bool):
        raise ConfigError("pack_mirror: must be true or false")
    return BundleConfig(
        camera_alerts=camera_alerts,
        pack_mirror=pack_mirror,
        state=state,
        domain=domain,
        name=name,
        acme_email=acme_email,
        extract_url=extract_url,
        feeds=_check_feeds(data.get("feeds")),
        memory=_check_memory(data.get("memory")),
    )


def extract_urls(cfg: BundleConfig) -> dict[str, str | None]:
    if cfg.extract_url:
        return {"pbf": cfg.extract_url, "md5": cfg.extract_url + ".md5", "poly": None}
    return {
        "pbf": f"{GEOFABRIK_US}/{cfg.state}-latest.osm.pbf",
        "md5": f"{GEOFABRIK_US}/{cfg.state}-latest.osm.pbf.md5",
        "poly": f"{GEOFABRIK_US}/{cfg.state}.poly",
    }
