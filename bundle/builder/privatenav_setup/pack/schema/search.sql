-- search.sqlite: on-device search for one pack (spec §7.2, §7.6).
-- The single source of truth for the pipeline (Python) and the app (Kotlin); both test against it.
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID;
CREATE TABLE entries(id INTEGER PRIMARY KEY, name TEXT, housenumber TEXT, street TEXT,
  city TEXT, kind TEXT, category TEXT, lat REAL, lon REAL, weight REAL, alt TEXT);
  -- kind: place | poi | address | street; category: e.g. "Restaurant", "City"
  -- alt: expanded and contracted forms ("peachtree street northeast"), written by the pipeline. It is a column
  -- here because entries_fts is an external-content table: every FTS column must exist in entries, or
  -- 'rebuild' fails with "no such column: T.alt" (the §7.2 DDL as first written lacked it).
CREATE VIRTUAL TABLE entries_fts USING fts5(name, street, city, alt,
  content='entries', content_rowid='id',
  tokenize="unicode61 remove_diacritics 2", prefix='2 3 4');
CREATE TABLE abbreviations(short TEXT PRIMARY KEY, long TEXT) WITHOUT ROWID; -- st→street, rd→road, hwy→highway, ...
