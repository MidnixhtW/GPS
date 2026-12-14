-- data.sqlite: segments, segment tiles and places for one pack (spec §7.2).
-- The single source of truth for the pipeline (Python) and the app (Kotlin); both test against it.
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID;     -- version, format
CREATE TABLE segments(key TEXT PRIMARY KEY, way_id INTEGER, idx INTEGER, edge_id INTEGER,
  road_class TEXT, tile_x INTEGER, tile_y INTEGER, shape TEXT) WITHOUT ROWID;  -- shape: polyline6
CREATE TABLE segment_tiles(tile_x INTEGER, tile_y INTEGER, key TEXT,
  PRIMARY KEY(tile_x, tile_y, key)) WITHOUT ROWID;               -- every tile a shape touches (as segment tiles today)
CREATE TABLE places(id INTEGER PRIMARY KEY, k TEXT, lat REAL, lon REAL, n TEXT, m INTEGER,
  s TEXT, d TEXT, tile_x INTEGER, tile_y INTEGER);               -- same fields as place tiles
CREATE INDEX places_tile ON places(tile_x, tile_y);
