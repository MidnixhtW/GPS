"""Helper for the hub-only setup.sh (Python standard library only; run with python3 -I, 3.11 or newer).

    hub_only.py config <hub-only.toml>                         check the config; print KEY=value lines for setup.sh
    hub_only.py key <pub.json>                                 exit 1 unless it is a real Ed25519 public key
    hub_only.py manifest-url <catalog.json> <catalog-url> <pack>   the URL of <pack>'s manifest in a verified catalog
    hub_only.py hub-toml <hub-only.toml> <manifest.json> <pub.json> <catalog-url> [--mirror]   print hub.toml

Config errors exit 2 and name the field. Every value printed for the shell has been checked (no spaces, no quotes).
"""

from __future__ import annotations

import base64
import json
import re
import sys
import tomllib
from pathlib import Path
from urllib.parse import urljoin, urlsplit

DEFAULT_CATALOG = "https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json"
SOURCE_URL = "https://github.com/MidnixhtW/GPS"
PACKS_DIR = "/var/lib/private-nav/packs"
# Where a mirror of the default catalog's layout puts the catalog (tools/mirror-packs.sh keeps relative paths).
MIRROR_CATALOG = "packs/packs/catalog.json"

_LABEL = re.compile(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
_EMAIL = re.compile(r"[^\s@]+@[^\s@]+\.[^\s@]+")
_PACK = re.compile(r"[a-z0-9][a-z0-9-]{0,63}")
_LOOPBACK = ("127.0.0.1", "localhost", "[::1]")


class ConfigError(Exception):
    pass


def _plain(value: str) -> bool:
    return value.isprintable() and not any(c.isspace() for c in value) and not any(c in value for c in "\"'`$\\")


def _text(data: dict, key: str, required: bool) -> str | None:
    value = data.get(key)
    if value is None:
        if required:
            raise ConfigError(f'{key}: missing (add {key} = "..." to hub-only.toml)')
        return None
    if not isinstance(value, str) or not value.strip():
        raise ConfigError(f"{key}: must be non-empty text in quotes")
    return value.strip()


def catalog_ok(url: str) -> bool:
    """https only; plain http only on this machine (tests, a local mirror), as the hub itself allows."""
    s = urlsplit(url)
    if not _plain(url) or not s.netloc:
        return False
    return s.scheme == "https" or (s.scheme == "http" and s.netloc.rsplit(":", 1)[0] in _LOOPBACK)


def load_config(path: Path) -> dict:
    try:
        data = tomllib.loads(Path(path).read_text())
    except FileNotFoundError:
        raise ConfigError(f"{path} not found (copy hub-only.example.toml to hub-only.toml and edit it)") from None
    except tomllib.TOMLDecodeError as e:
        raise ConfigError(f"{path} is not valid TOML: {e}") from None
    known = {"name", "domain", "pack", "acme_email", "mirror", "catalog"}
    for key in data:
        if key not in known:
            raise ConfigError(f"{key}: unknown setting (use {', '.join(sorted(known))})")
    name = _text(data, "name", True)
    domain = _text(data, "domain", True)
    labels = domain.split(".")
    if "://" in domain or "/" in domain or len(domain) > 253 or not all(_LABEL.fullmatch(l) for l in labels):
        raise ConfigError(f"domain: give only the host name, like hub.example.org (got {domain!r})")
    pack = _text(data, "pack", True)
    if not _PACK.fullmatch(pack):
        raise ConfigError(f"pack: {pack!r} is not a pack id (lower-case letters, digits and '-', like georgia)")
    email = _text(data, "acme_email", False)
    if email is not None and not (_plain(email) and _EMAIL.fullmatch(email)):
        raise ConfigError(f"acme_email: {email!r} is not an email address")
    mirror = data.get("mirror", False)
    if not isinstance(mirror, bool):
        raise ConfigError("mirror: must be true or false")
    catalog = _text(data, "catalog", False) or DEFAULT_CATALOG
    if not catalog_ok(catalog):
        raise ConfigError("catalog: must be an https:// URL")
    return {"name": name, "domain": domain, "pack": pack, "acme_email": email or "", "mirror": mirror, "catalog": catalog}


def load_key(path: Path) -> dict:
    """The pack signing key's public half, as tools/pack-key.sh writes it; raises ValueError for anything else."""
    try:
        k = json.loads(Path(path).read_text())
        raw = base64.b64decode(k["public_key"], validate=True)
    except (OSError, ValueError, KeyError, TypeError) as e:
        raise ValueError(f"{path}: not a public key file ({e.__class__.__name__})") from None
    if len(raw) != 32 or not isinstance(k.get("key_id"), str) or not _PACK.fullmatch(k["key_id"]) or k["key_id"] == "placeholder":
        raise ValueError(f"{path}: not a pack signing key (the placeholder, or a malformed key)")
    return {"key_id": k["key_id"], "public_key": k["public_key"]}


def manifest_url(catalog_path: Path, catalog_url: str, pack: str) -> str:
    c = json.loads(Path(catalog_path).read_text())
    if c.get("format") != 1:
        raise ConfigError(f"catalog: format {c.get('format')!r} is not 1")
    entry = next((p for p in c.get("packs", []) if p.get("id") == pack), None)
    if entry is None:
        listed = ", ".join(p.get("id", "?") for p in c.get("packs", [])) or "none"
        raise ConfigError(f"pack: the catalog lists no pack {pack!r} (it lists: {listed})")
    url = urljoin(catalog_url, entry["manifest"])
    a, b = urlsplit(url), urlsplit(catalog_url)
    if (a.scheme, a.netloc) != (b.scheme, b.netloc) or not _plain(url):
        raise ConfigError(f"catalog: the manifest of {pack!r} is on another host")
    return url


def _string(s: str) -> str:
    out = []
    for c in s:
        if c in '"\\':
            out.append("\\" + c)
        elif ord(c) < 0x20 or ord(c) == 0x7F:
            out.append(f"\\u{ord(c):04X}")
        else:
            out.append(c)
    return '"' + "".join(out) + '"'


def _value(v) -> str:
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, (int, float)):
        return repr(v)
    if isinstance(v, str):
        return _string(v)
    if isinstance(v, list):
        return "[" + ", ".join(_value(x) for x in v) + "]"
    if isinstance(v, dict):
        return "{ " + ", ".join(f"{k} = {_value(x)}" for k, x in v.items()) + " }"
    raise TypeError(type(v).__name__)


def hub_toml(cfg: dict, manifest: dict, key: dict, catalog_url: str, mirror: bool) -> str:
    if manifest.get("id") != cfg["pack"]:
        raise ConfigError(f"manifest: it is for pack {manifest.get('id')!r}, not {cfg['pack']!r}")
    coverage = manifest.get("coverage")
    if not isinstance(coverage, dict) or coverage.get("type") not in ("Polygon", "MultiPolygon"):
        raise ConfigError("manifest: no coverage polygon")
    out = [
        "# Generated by setup.sh from hub-only.toml and the signed manifest of the pack. Edit hub-only.toml and re-run.\n",
        f"name = {_value(cfg['name'])}\n",
        'listen = "0.0.0.0:8080"\n',
        'database = "/var/lib/private-nav/hub.db"\n',
        f"source = {_value(SOURCE_URL)}\n",
        "trust_proxy = true\n\n",
        "[coverage]\n",
        f"type = {_value(coverage['type'])}\n",
        f"coordinates = {json.dumps(coverage['coordinates'])}\n\n",
    ]
    if mirror:
        out += ["[services]\n", f"packs = {_value('https://' + cfg['domain'] + '/' + MIRROR_CATALOG)}\n\n"]
    out += [
        "[packs]\n",
        f"catalog = {_value(catalog_url)}\n",
        f"public_keys = [{_value(key)}]\n",
        f"ids = {_value([cfg['pack']])}\n",
        f"dir = {_value(PACKS_DIR)}\n",
    ]
    return "".join(out)


def main(argv: list[str]) -> int:
    try:
        cmd = argv[0] if argv else ""
        if cmd == "config" and len(argv) == 2:
            cfg = load_config(Path(argv[1]))
            for k in ("domain", "pack", "acme_email", "catalog"):
                print(f"{k.upper()}={cfg[k]}")
            print(f"MIRROR={1 if cfg['mirror'] else 0}")
            return 0
        if cmd == "key" and len(argv) == 2:
            try:
                load_key(Path(argv[1]))
            except ValueError as e:
                print(e, file=sys.stderr)
                return 1
            return 0
        if cmd == "manifest-url" and len(argv) == 4:
            print(manifest_url(Path(argv[1]), argv[2], argv[3]))
            return 0
        if cmd == "hub-toml" and len(argv) in (5, 6) and argv[5:] in ([], ["--mirror"]):
            cfg = load_config(Path(argv[1]))
            manifest = json.loads(Path(argv[2]).read_text())
            sys.stdout.write(hub_toml(cfg, manifest, load_key(Path(argv[3])), argv[4], argv[5:] == ["--mirror"]))
            return 0
    except ConfigError as e:
        print(f"hub-only: {e}", file=sys.stderr)
        return 2
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
