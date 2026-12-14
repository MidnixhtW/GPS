"""The signed pack catalog (plan Task 32, spec §7.2): one entry per pack, pointing at its newest manifest."""

from __future__ import annotations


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


def update_catalog(catalog: dict | None, manifest: dict, manifest_ref: str, updated: str) -> dict:
    """The catalog with `manifest`'s pack entry added or replaced (same id), sizes from the manifest, packs sorted
    by id. `manifest_ref` is the manifest's URL, relative to the catalog (or absolute https)."""
    if catalog is not None and catalog.get("format") != 1:
        raise ValueError(f"catalog format {catalog.get('format')!r} is not 1")
    if manifest.get("format") != 1:
        raise ValueError(f"manifest format {manifest.get('format')!r} is not 1")
    download, disk = sizes(manifest)
    entry = {
        "id": manifest["id"], "name": manifest["name"], "version": manifest["version"], "manifest": manifest_ref,
        "download_bytes": download, "disk_bytes": disk, "bbox": [round(v, 4) for v in _bbox(manifest["coverage"])],
    }
    packs = [p for p in (catalog or {}).get("packs", []) if p.get("id") != manifest["id"]] + [entry]
    return {"format": 1, "updated": updated, "packs": sorted(packs, key=lambda p: p["id"])}
