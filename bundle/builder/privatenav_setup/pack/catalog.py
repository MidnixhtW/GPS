"""The signed pack catalog (plan Task 32, spec §7.2): one entry per pack, pointing at its newest manifest."""

from __future__ import annotations

import re
from decimal import ROUND_CEILING, ROUND_FLOOR, Decimal

_STEP = Decimal("0.0001")
_UTC_TIME = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")


def is_utc_time(s: str) -> bool:
    """The only time form catalogs and manifests use (YYYY-MM-DDTHH:MM:SSZ), so the hub's string comparison and the
    app's instant comparison agree (packs/schema/order-vectors.json)."""
    return isinstance(s, str) and _UTC_TIME.fullmatch(s) is not None


def _out(v: float, rounding: str) -> float:
    """To 4 decimals, rounded outward so the catalog box never shrinks inside the coverage (review M7)."""
    return float(Decimal(repr(v)).quantize(_STEP, rounding=rounding))


def _version_key(v: str) -> tuple[str, int]:
    """YYYY-MM-DD[-n]: a same-day rebuild (-2, -3, ...) is newer than the plain date, and -1 equals it (the app and
    the hub follow the same rule, packs/schema/order-vectors.json)."""
    date, n = v[:10], v[11:]
    return date, int(n) if n else 1


def _bbox(geometry: dict) -> list[float]:
    polys = [geometry["coordinates"]] if geometry["type"] == "Polygon" else geometry["coordinates"]
    pts = [p for poly in polys for ring in poly for p in ring]
    if not pts:
        raise ValueError("coverage has no points")
    return [min(p[0] for p in pts), min(p[1] for p in pts), max(p[0] for p in pts), max(p[1] for p in pts)]


def sizes(manifest: dict) -> tuple[int, int]:
    """(download_bytes, disk_bytes) of a manifest's phone files. A style.tar is also unpacked on the phone."""
    phone = [f for f in manifest["files"] if f.get("phone", True)]
    download = sum(f["bytes"] for f in phone)
    disk = sum(f.get("unpacked_bytes", f["bytes"]) for f in phone)
    disk += sum(f.get("unpacked_bytes", f["bytes"]) for f in phone if f["role"] == "style")
    return download, disk


def update_catalog(catalog: dict | None, manifest: dict, manifest_ref: str, updated: str, *, force: bool = False) -> dict:
    """The catalog with `manifest`'s pack entry added or replaced (same id), sizes from the manifest, packs sorted
    by id. `manifest_ref` is the manifest's URL, relative to the catalog (or absolute https).

    Refused unless `force`, because the app's anti-rollback would refuse the result (review M7): a manifest older
    than the catalog's entry for that pack, and an `updated` time not later than the old catalog's."""
    if catalog is not None and catalog.get("format") != 1:
        raise ValueError(f"catalog format {catalog.get('format')!r} is not 1")
    if manifest.get("format") != 1:
        raise ValueError(f"manifest format {manifest.get('format')!r} is not 1")
    if not is_utc_time(updated):
        raise ValueError(f"updated {updated!r} is not YYYY-MM-DDTHH:MM:SSZ")
    if catalog is not None and not force:
        old = next((p for p in catalog.get("packs", []) if p.get("id") == manifest["id"]), None)
        if old is not None and _version_key(manifest["version"]) < _version_key(old["version"]):
            raise ValueError(f"{manifest['id']} {manifest['version']} is older than the catalog's {old['version']} "
                             "(--force to step back)")
        if catalog.get("updated") and updated <= catalog["updated"]:
            raise ValueError(f"updated {updated} is not later than the catalog's {catalog['updated']} (--force)")
    download, disk = sizes(manifest)
    entry = {
        "id": manifest["id"], "name": manifest["name"], "version": manifest["version"], "manifest": manifest_ref,
        "download_bytes": download, "disk_bytes": disk, "bbox": [_out(v, r) for v, r in zip(_bbox(manifest["coverage"]), (ROUND_FLOOR, ROUND_FLOOR, ROUND_CEILING, ROUND_CEILING))],
    }
    packs = [p for p in (catalog or {}).get("packs", []) if p.get("id") != manifest["id"]] + [entry]
    return {"format": 1, "updated": updated, "packs": sorted(packs, key=lambda p: p["id"])}
