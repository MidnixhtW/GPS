"""search.sqlite with FTS5, alt forms and abbreviations (plan Task 29, spec §7.2, §7.6)."""

import sqlite3

import pytest

from conftest import FIX, REPO
from privatenav_setup.pack.search_index import (
    ABBREVIATIONS,
    Row,
    alt_forms,
    alt_for,
    assign_cities,
    collect_rows,
    ref_forms,
    write_search_db,
)


@pytest.fixture(scope="module")
def db(tmp_path_factory):
    rows = collect_rows(FIX / "search.osm")
    assign_cities(rows, FIX / "search.osm")
    path = tmp_path_factory.mktemp("search") / "search.sqlite"
    write_search_db(rows, path, "2026-12-14")
    con = sqlite3.connect(path)
    yield con
    con.close()


def match(db, q):
    return [r[0] for r in db.execute(
        "SELECT e.name FROM entries_fts JOIN entries e ON e.id = entries_fts.rowid WHERE entries_fts MATCH ? "
        "ORDER BY bm25(entries_fts, 10, 4, 2, 3)", (q,))]


def test_alt_forms():
    assert "peachtree street northeast" in alt_forms("Peachtree St NE")
    assert "peachtree st ne" in alt_forms("Peachtree Street Northeast")
    assert "mount zion road" in alt_forms("Mt. Zion Rd")
    assert alt_forms("Café Señor") == "cafe senor"


def test_abbreviation_table_covers_plan_list():
    want = {"st": "street", "rd": "road", "ave": "avenue", "blvd": "boulevard", "dr": "drive", "ln": "lane",
            "hwy": "highway", "pkwy": "parkway", "ct": "court", "pl": "place", "sq": "square", "cir": "circle",
            "n": "north", "s": "south", "e": "east", "w": "west", "ne": "northeast", "nw": "northwest",
            "se": "southeast", "sw": "southwest", "mt": "mount", "ft": "fort", "i": "interstate", "us": "us"}
    assert want.items() <= ABBREVIATIONS.items()


def test_ref_forms():
    assert set(ref_forms("I 75").split()) >= {"i75", "interstate75", "i", "75", "interstate"}
    assert set(ref_forms("US 29;GA 8").split()) >= {"us29", "highway29", "hwy29", "ga8", "highway8", "sr8"}
    assert ref_forms(None) == ""


def test_alt_for_rows():
    street = Row("Ponce Ave", None, "Ponce Ave", "X", "street", None, 0, 0, 0, ref="GA 78")
    alt = alt_for(street)
    assert "ponce avenue" in alt and "highway78" in alt and "ga78" in alt
    address = Row("123 South Ave", "123", "South Ave", "X", "address", None, 0, 0, 0)
    assert "south avenue" in alt_for(address)


def test_alt_holds_only_forms_that_differ():
    """Review M8: the plain name is already in the name and street columns; repeating it in alt (bm25 weight 3)
    would count every name word twice."""
    assert alt_for(Row("Piedmont Hospital", None, None, "X", "poi", "Hospital", 0, 0, 0)) == ""
    alt = alt_for(Row("Peachtree St NE", None, "Peachtree St NE", "X", "street", None, 0, 0, 0))
    assert alt == "peachtree street northeast"
    assert alt_for(Row("Gridtown Café", None, None, "X", "poi", None, 0, 0, 0)) == ""  # diacritics: the tokenizer


def test_prefix_query_finds_poi(db):
    assert "Piedmont Hospital" in match(db, '"piedm"*')


def test_long_form_finds_short_name(db):
    # The app expands only short → long; the long form typed finds "Peachtree St NE" through alt (P3 review).
    assert "Peachtree St NE" in match(db, '"peachtree"* AND "street"*')
    assert "Peachtree St NE" in match(db, '"peachtree"* AND ("northeast"* OR "ne"*)')


def test_road_numbers_find_the_road(db):
    assert match(db, '"i75"*')[0] == "I-75"
    assert match(db, '("highway"* OR "highway78"*)')[0] == "Ponce Ave"
    assert "Ponce Ave" in match(db, '"ga78"*')


def test_address_by_street(db):
    assert "123 South Ave" in match(db, '"south"* AND "avenue"*')


def test_abbreviations_table_filled(db):
    got = dict(db.execute("SELECT short, long FROM abbreviations"))
    assert got == ABBREVIATIONS


def test_rows_and_meta(db):
    assert dict(db.execute("SELECT k, v FROM meta")) == {"format": "1", "version": "2026-12-14"}
    n = db.execute("SELECT count(*) FROM entries").fetchone()[0]
    assert n == db.execute("SELECT count(*) FROM entries_fts").fetchone()[0] > 20
    kinds = {r[0] for r in db.execute("SELECT DISTINCT kind FROM entries")}
    assert kinds == {"place", "poi", "address", "street"}
    assert db.execute("SELECT count(*) FROM entries WHERE lat IS NULL OR lon IS NULL OR name IS NULL").fetchone()[0] == 0


def test_rollback_journal_not_wal(db):
    assert db.execute("PRAGMA journal_mode").fetchone()[0] == "delete"
    assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
    db.execute("INSERT INTO entries_fts(entries_fts, rank) VALUES('integrity-check', 1)")


def test_db_opens_in_kotlin_reader_schema(db):
    ref = sqlite3.connect(":memory:")
    ref.executescript((REPO / "packs/schema/search.sql").read_text())
    q = "SELECT type, name, sql FROM sqlite_master ORDER BY name"
    assert db.execute(q).fetchall() == ref.execute(q).fetchall()


def test_same_input_same_bytes(tmp_path):
    rows = collect_rows(FIX / "search.osm")
    assign_cities(rows, FIX / "search.osm")
    write_search_db(rows, tmp_path / "a.sqlite", "v")
    write_search_db(rows, tmp_path / "b.sqlite", "v")
    assert (tmp_path / "a.sqlite").read_bytes() == (tmp_path / "b.sqlite").read_bytes()
