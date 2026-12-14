"""Map pack pipeline (spec §7.1, §7.2): python -m privatenav_setup.pack build --definition <name|path> --out <dir>."""

from pathlib import Path


def checkout_file(rel: str) -> Path | None:
    """A file of the repository checkout, by its path from the repository root: next to this package (a source tree
    or an editable install), else under the current folder or one of its parents (a non-editable install run from a
    checkout, as CI may do; P4 review I2). None when neither has it."""
    here = Path(__file__).resolve()
    roots = [here.parents[3], Path.cwd(), *Path.cwd().parents]
    for root in roots:
        p = root / rel
        if p.is_file():
            return p
    return None
