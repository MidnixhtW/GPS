"""python -m privatenav_setup.pack build --definition <name|path> --out <dir> [--work <dir>] [--tiles-stub]
[--version YYYY-MM-DD]"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

from .definitions import PackDefError, load


def build(args) -> int:
    pdef = load(args.definition)
    raise NotImplementedError(f"pack build for {pdef.id}: stages are wired in later tasks")


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(prog="privatenav_setup.pack", description="Build Private Nav map packs.")
    sub = p.add_subparsers(dest="command", required=True)
    b = sub.add_parser("build", help="build a pack into --out")
    b.add_argument("--definition", required=True, help="definition name (georgia) or path to a .toml")
    b.add_argument("--out", type=Path, required=True, help="where the release assets and manifest.json go")
    b.add_argument("--work", type=Path, help="work folder (default: <out>/../work-<id>)")
    b.add_argument("--tiles-stub", action="store_true", help="write a one-tile PMTiles stub instead of running Planetiler")
    b.add_argument("--version", dest="pack_version", help="pack version YYYY-MM-DD[-n] (default: today, UTC)")
    args = p.parse_args(argv)
    try:
        if args.command == "build":
            return build(args)
    except PackDefError as e:
        print(f"pack: {e}", file=sys.stderr)
        return 2
    return 1


if __name__ == "__main__":
    sys.exit(main())
