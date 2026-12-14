use std::sync::Mutex;

use rusqlite::{params, Connection, Row};
use uuid::Uuid;

use super::model::{Report, ReportType, Source};
use super::rules::{corroborates, is_expired, is_removed, is_visible, MERGE_RADIUS_M};
use crate::feeds::OfficialIncident;
use crate::geo::{distance_m, round_coord, tile_for, Tile};

const ZOOM: u8 = 12;
const COLUMNS: &str = "id, kind, lat, lon, created_minute, last_confirmed_minute, \
                       still_votes, gone_votes, corroborated, source";

pub enum VoteOutcome {
    Recorded,
    NotFound,
}

pub struct ReportStore {
    conn: Mutex<Connection>,
}

/// Round to 4 decimals and turn -0.0 into 0.0.
fn normalize(v: f64) -> f64 {
    round_coord(v) + 0.0
}

fn source_to_db(s: &Source) -> String {
    match s {
        Source::User => "user".to_string(),
        Source::Official(feed) => format!("official:{feed}"),
    }
}

fn source_from_db(s: &str) -> Source {
    match s.strip_prefix("official:") {
        Some(feed) => Source::Official(feed.to_string()),
        None => Source::User,
    }
}

fn row_to_report(row: &Row) -> rusqlite::Result<Report> {
    let id: String = row.get(0)?;
    let kind: String = row.get(1)?;
    let source: String = row.get(9)?;
    let bad = |what: &str| {
        rusqlite::Error::FromSqlConversionFailure(
            0,
            rusqlite::types::Type::Text,
            what.to_string().into(),
        )
    };
    Ok(Report {
        id: Uuid::parse_str(&id).map_err(|_| bad("bad uuid"))?,
        kind: ReportType::from_str(&kind).ok_or_else(|| bad("bad kind"))?,
        lat: row.get(2)?,
        lon: row.get(3)?,
        created_minute: row.get(4)?,
        last_confirmed_minute: row.get(5)?,
        still_votes: row.get(6)?,
        gone_votes: row.get(7)?,
        corroborated: row.get::<_, i64>(8)? != 0,
        source: source_from_db(&source),
    })
}

fn insert(conn: &Connection, r: &Report) -> rusqlite::Result<()> {
    let t = tile_for(r.lat, r.lon, ZOOM);
    conn.execute(
        "INSERT INTO reports (id, kind, lat, lon, created_minute, last_confirmed_minute, \
         still_votes, gone_votes, corroborated, source, tile_x, tile_y) \
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
        params![
            r.id.to_string(),
            r.kind.as_str(),
            r.lat,
            r.lon,
            r.created_minute,
            r.last_confirmed_minute,
            r.still_votes,
            r.gone_votes,
            r.corroborated as i64,
            source_to_db(&r.source),
            t.x,
            t.y
        ],
    )?;
    Ok(())
}

impl ReportStore {
    pub fn open(path: &str) -> rusqlite::Result<Self> {
        let conn = Connection::open(path)?;
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS reports (
                id TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                created_minute INTEGER NOT NULL,
                last_confirmed_minute INTEGER NOT NULL,
                still_votes INTEGER NOT NULL,
                gone_votes INTEGER NOT NULL,
                corroborated INTEGER NOT NULL,
                source TEXT NOT NULL,
                tile_x INTEGER NOT NULL,
                tile_y INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS reports_tile ON reports (tile_x, tile_y);",
        )?;
        Ok(ReportStore {
            conn: Mutex::new(conn),
        })
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Store a user report, or confirm a nearby active one of the same type.
    pub fn submit(&self, kind: ReportType, lat: f64, lon: f64, now: i64) -> rusqlite::Result<Uuid> {
        let (lat, lon) = (normalize(lat), normalize(lon));
        let t = tile_for(lat, lon, ZOOM);
        let conn = self.lock();

        let mut stmt = conn.prepare(&format!(
            "SELECT {COLUMNS} FROM reports WHERE kind = ?1 AND source = 'user' \
             AND tile_x BETWEEN ?2 AND ?3 AND tile_y BETWEEN ?4 AND ?5"
        ))?;
        let candidates = stmt
            .query_map(
                params![
                    kind.as_str(),
                    t.x.saturating_sub(1),
                    t.x + 1,
                    t.y.saturating_sub(1),
                    t.y + 1
                ],
                row_to_report,
            )?
            .collect::<rusqlite::Result<Vec<_>>>()?;

        let nearest = candidates
            .into_iter()
            .filter(|r| !is_expired(r, now) && !is_removed(r))
            .map(|r| (distance_m(lat, lon, r.lat, r.lon), r))
            .filter(|(d, _)| *d <= MERGE_RADIUS_M)
            .min_by(|a, b| a.0.total_cmp(&b.0))
            .map(|(_, r)| r);

        if let Some(existing) = nearest {
            confirm(&conn, &existing, now)?;
            return Ok(existing.id);
        }

        let id = Uuid::new_v4();
        insert(
            &conn,
            &Report {
                id,
                kind,
                lat,
                lon,
                created_minute: now,
                last_confirmed_minute: now,
                still_votes: 0,
                gone_votes: 0,
                corroborated: false,
                source: Source::User,
            },
        )?;
        Ok(id)
    }

    pub fn vote(&self, id: Uuid, still_there: bool, now: i64) -> rusqlite::Result<VoteOutcome> {
        let conn = self.lock();
        let existing = conn
            .query_row(
                &format!("SELECT {COLUMNS} FROM reports WHERE id = ?1"),
                params![id.to_string()],
                row_to_report,
            )
            .map(Some)
            .or_else(|e| match e {
                rusqlite::Error::QueryReturnedNoRows => Ok(None),
                e => Err(e),
            })?;
        let Some(mut r) = existing else {
            return Ok(VoteOutcome::NotFound);
        };
        if is_expired(&r, now) || is_removed(&r) {
            return Ok(VoteOutcome::NotFound);
        }
        if matches!(r.source, Source::Official(_)) {
            // Official rows are managed by their feed; votes change nothing.
            return Ok(VoteOutcome::Recorded);
        }
        if still_there {
            confirm(&conn, &r, now)?;
        } else {
            r.gone_votes += 1;
            if is_removed(&r) {
                conn.execute("DELETE FROM reports WHERE id = ?1", params![id.to_string()])?;
            } else {
                conn.execute(
                    "UPDATE reports SET gone_votes = ?1 WHERE id = ?2",
                    params![r.gone_votes, id.to_string()],
                )?;
            }
        }
        Ok(VoteOutcome::Recorded)
    }

    /// Visible, unexpired reports in a tile.
    pub fn in_tile(&self, tile: Tile, now: i64) -> rusqlite::Result<Vec<Report>> {
        let conn = self.lock();
        let mut stmt = conn.prepare(&format!(
            "SELECT {COLUMNS} FROM reports WHERE tile_x = ?1 AND tile_y = ?2"
        ))?;
        let rows = stmt
            .query_map(params![tile.x, tile.y], row_to_report)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows
            .into_iter()
            .filter(|r| is_visible(r) && !is_expired(r, now) && !is_removed(r))
            .collect())
    }

    /// Delete expired user reports; returns how many were removed.
    pub fn purge_expired(&self, now: i64) -> rusqlite::Result<usize> {
        let conn = self.lock();
        let mut stmt = conn.prepare(&format!(
            "SELECT {COLUMNS} FROM reports WHERE source = 'user'"
        ))?;
        let expired: Vec<String> = stmt
            .query_map([], row_to_report)?
            .collect::<rusqlite::Result<Vec<_>>>()?
            .into_iter()
            .filter(|r| is_expired(r, now))
            .map(|r| r.id.to_string())
            .collect();
        drop(stmt);
        for id in &expired {
            conn.execute("DELETE FROM reports WHERE id = ?1", params![id])?;
        }
        Ok(expired.len())
    }

    /// Atomically replace all rows of one official feed.
    pub fn replace_official(
        &self,
        feed: &str,
        incidents: &[OfficialIncident],
    ) -> rusqlite::Result<()> {
        let mut conn = self.lock();
        let tx = conn.transaction()?;
        let source = source_to_db(&Source::Official(feed.to_string()));
        tx.execute("DELETE FROM reports WHERE source = ?1", params![source])?;
        for i in incidents {
            let (lat, lon) = (normalize(i.lat), normalize(i.lon));
            insert(
                &tx,
                &Report {
                    id: Uuid::new_v4(),
                    kind: i.kind,
                    lat,
                    lon,
                    created_minute: 0,
                    last_confirmed_minute: 0,
                    still_votes: 0,
                    gone_votes: 0,
                    corroborated: true,
                    source: Source::Official(feed.to_string()),
                },
            )?;
        }
        tx.commit()
    }
}

/// Record a confirmation ("still there" vote or merged report).
fn confirm(conn: &Connection, r: &Report, now: i64) -> rusqlite::Result<()> {
    let corroborated = r.corroborated || corroborates(r, now);
    conn.execute(
        "UPDATE reports SET last_confirmed_minute = ?1, still_votes = still_votes + 1, \
         corroborated = ?2 WHERE id = ?3",
        params![now, corroborated as i64, r.id.to_string()],
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store() -> ReportStore {
        ReportStore::open(":memory:").unwrap()
    }

    #[test]
    fn second_nearby_report_merges_and_corroborates() {
        let s = store();
        let a = s
            .submit(ReportType::Crash, 40.71280, -74.00600, 100)
            .unwrap();
        let t = tile_for(40.7128, -74.006, 12);
        assert!(s.in_tile(t, 100).unwrap().is_empty());
        let b = s
            .submit(ReportType::Crash, 40.71300, -74.00600, 105)
            .unwrap();
        assert_eq!(a, b);
        assert_eq!(s.in_tile(t, 105).unwrap().len(), 1);
    }

    #[test]
    fn different_type_does_not_merge() {
        let s = store();
        let a = s.submit(ReportType::Crash, 40.7128, -74.006, 100).unwrap();
        let b = s.submit(ReportType::Police, 40.7128, -74.006, 101).unwrap();
        assert_ne!(a, b);
    }

    #[test]
    fn late_second_report_extends_but_does_not_corroborate() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let a = s.submit(ReportType::Crash, 40.7128, -74.006, 100).unwrap();
        let b = s.submit(ReportType::Crash, 40.7128, -74.006, 111).unwrap();
        assert_eq!(a, b);
        assert!(s.in_tile(t, 111).unwrap().is_empty());
        // last_confirmed was extended: still active (not purged) well past the first report's TTL
        assert_eq!(s.purge_expired(225).unwrap(), 0);
        assert_eq!(s.purge_expired(232).unwrap(), 1);
    }

    #[test]
    fn gone_votes_delete() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let id = s.submit(ReportType::Hazard, 40.7128, -74.006, 100).unwrap();
        s.submit(ReportType::Hazard, 40.7128, -74.006, 101).unwrap(); // still_votes = 1
        assert!(matches!(
            s.vote(id, false, 102).unwrap(),
            VoteOutcome::Recorded
        ));
        assert!(matches!(
            s.vote(id, false, 102).unwrap(),
            VoteOutcome::Recorded
        ));
        assert_eq!(s.in_tile(t, 102).unwrap().len(), 1);
        assert!(matches!(
            s.vote(id, false, 102).unwrap(),
            VoteOutcome::Recorded
        ));
        assert!(s.in_tile(t, 102).unwrap().is_empty());
        assert!(matches!(
            s.vote(id, true, 103).unwrap(),
            VoteOutcome::NotFound
        ));
    }

    #[test]
    fn still_vote_confirms() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let id = s.submit(ReportType::Hazard, 40.7128, -74.006, 100).unwrap();
        assert!(matches!(
            s.vote(id, true, 105).unwrap(),
            VoteOutcome::Recorded
        ));
        let r = &s.in_tile(t, 105).unwrap()[0];
        assert_eq!((r.still_votes, r.last_confirmed_minute), (1, 105));
    }

    #[test]
    fn unknown_id_vote_is_not_found() {
        let s = store();
        assert!(matches!(
            s.vote(Uuid::new_v4(), true, 0).unwrap(),
            VoteOutcome::NotFound
        ));
    }

    #[test]
    fn expired_reports_hidden_and_purged() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let id = s.submit(ReportType::Crash, 40.7128, -74.006, 0).unwrap();
        s.submit(ReportType::Crash, 40.7128, -74.006, 0).unwrap();
        assert_eq!(s.in_tile(t, 120).unwrap().len(), 1);
        assert!(s.in_tile(t, 121).unwrap().is_empty());
        assert!(matches!(
            s.vote(id, true, 121).unwrap(),
            VoteOutcome::NotFound
        ));
        assert_eq!(s.purge_expired(121).unwrap(), 1);
        assert_eq!(s.purge_expired(121).unwrap(), 0);
    }

    #[test]
    fn boundary_report_in_exactly_one_tile() {
        // Tile edge lon = -74.091796875 (tile 1205 starts here). Raw -74.09179 is in
        // tile 1205, but it rounds to -74.0918 which is in tile 1204.
        let raw_lon = -74.09179;
        assert_eq!(tile_for(40.7128, raw_lon, 12).x, 1205);
        let stored = tile_for(40.7128, round_coord(raw_lon), 12);
        assert_eq!(stored.x, 1204);
        let s = store();
        s.submit(ReportType::Crash, 40.7128, raw_lon, 100).unwrap();
        s.submit(ReportType::Crash, 40.7128, raw_lon, 101).unwrap();
        assert_eq!(s.in_tile(stored, 101).unwrap().len(), 1);
        assert!(s
            .in_tile(
                Tile {
                    z: 12,
                    x: 1205,
                    y: stored.y
                },
                101
            )
            .unwrap()
            .is_empty());
    }

    #[test]
    fn lat_boundary_report_in_exactly_one_tile() {
        // Find a raw lat just around a tile row edge whose rounding crosses the edge.
        let raw_lat = (0..2000)
            .map(|i| 40.9 + i as f64 * 0.00001)
            .find(|&l| tile_for(l, -74.0, 12).y != tile_for(round_coord(l), -74.0, 12).y)
            .expect("a lat whose rounding crosses a tile edge");
        let raw_tile = tile_for(raw_lat, -74.0, 12);
        let stored = tile_for(round_coord(raw_lat), -74.0, 12);
        let s = store();
        s.submit(ReportType::Crash, raw_lat, -74.0, 100).unwrap();
        s.submit(ReportType::Crash, raw_lat, -74.0, 101).unwrap();
        assert_eq!(s.in_tile(stored, 101).unwrap().len(), 1);
        assert!(s.in_tile(raw_tile, 101).unwrap().is_empty());
    }

    #[test]
    fn votes_do_not_change_official_rows() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let inc = OfficialIncident {
            kind: ReportType::Closed,
            lat: 40.7128,
            lon: -74.006,
        };
        s.replace_official("wzdx", &[inc]).unwrap();
        let before = s.in_tile(t, 100).unwrap();
        let id = before[0].id;
        for _ in 0..5 {
            assert!(matches!(
                s.vote(id, false, 100).unwrap(),
                VoteOutcome::Recorded
            ));
        }
        assert!(matches!(
            s.vote(id, true, 100).unwrap(),
            VoteOutcome::Recorded
        ));
        assert_eq!(s.in_tile(t, 100).unwrap(), before);
    }

    #[test]
    fn coords_are_rounded_on_store() {
        let s = store();
        s.submit(ReportType::Crash, 40.712849, -74.006049, 100)
            .unwrap();
        s.submit(ReportType::Crash, 40.712849, -74.006049, 101)
            .unwrap();
        let r = &s.in_tile(tile_for(40.7128, -74.006, 12), 101).unwrap()[0];
        assert_eq!((r.lat, r.lon), (40.7128, -74.006));
    }

    #[test]
    fn negative_zero_is_normalized() {
        let s = store();
        s.submit(ReportType::Crash, -0.00001, 0.0, 100).unwrap();
        s.submit(ReportType::Crash, -0.00001, 0.0, 101).unwrap();
        let r = &s.in_tile(tile_for(0.0, 0.0, 12), 101).unwrap()[0];
        assert!(r.lat == 0.0 && r.lat.is_sign_positive());
    }

    #[test]
    fn replace_official_swaps_feed_rows() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let inc = |lat| OfficialIncident {
            kind: ReportType::Construction,
            lat,
            lon: -74.006,
        };
        s.replace_official("wzdx", &[inc(40.7128), inc(40.7129)])
            .unwrap();
        let rows = s.in_tile(t, 100_000).unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows
            .iter()
            .all(|r| r.source == Source::Official("wzdx".into()) && r.corroborated));
        s.replace_official("other", &[inc(40.7130)]).unwrap();
        s.replace_official("wzdx", &[inc(40.7128)]).unwrap();
        assert_eq!(s.in_tile(t, 100_000).unwrap().len(), 2); // 1 wzdx + 1 other
    }
}
