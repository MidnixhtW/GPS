"""The shared pack database schemas (packs/schema/*.sql).

In a checkout the files are read from packs/schema, the single source of truth; an installed package (the builder
image) uses the copies shipped next to this file, which a test keeps identical."""

from __future__ import annotations

from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_SCHEMA = HERE.parents[4] / "packs" / "schema"


def packaged(name: str) -> str:
    return (HERE / f"{name}.sql").read_text()


def sql(name: str) -> str:
    repo = REPO_SCHEMA / f"{name}.sql"
    return repo.read_text() if repo.is_file() else packaged(name)
