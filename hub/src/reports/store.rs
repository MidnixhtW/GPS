use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

use rusqlite::{params, Connection, Row};
use uuid::Uuid;

use super::model::{Report, ReportType, Source};
use super::rules::{corroborates, is_expired, is_removed, is_visible, ttl_minutes, MERGE_RADIUS_M};
use crate::feeds::OfficialIncident;
use crate::geo::{distance_m, round_coord, tile_for, Tile};

const ZOOM: u8 = 12;
/// Namespace for official-row ids: UUIDv5 over (feed, kind, lat, lon), so an
/// incident keeps its id across polls and votes on it keep working.
const OFFICIAL_ID_NAMESPACE: Uuid = Uuid::from_u128(0x6f1c_2b7e_94d3_4a5f_8e21_c0a9_57b3_d416);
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

fn official_id(feed: &str, kind: ReportType, lat: f64, lon: f64) -> Uuid {
    let name = format!("{feed}\u{0}{}\u{0}{lat}\u{0}{lon}", kind.as_str());
    Uuid::new_v5(&OFFICIAL_ID_NAMESPACE, name.as_bytes())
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
        // Overwrite deleted content so expired or removed reports cannot be
        // recovered from the database file.
        conn.execute_batch("PRAGMA secure_delete = ON;")?;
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

    /// Counts for the status page: (visible unexpired user reports, official
    /// incidents).
    pub fn counts(&self, now: i64) -> rusqlite::Result<(usize, usize)> {
        let conn = self.lock();
        let mut stmt = conn.prepare(&format!("SELECT {COLUMNS} FROM reports"))?;
        let mut counts = (0, 0);
        for r in stmt.query_map([], row_to_report)? {
            let r = r?;
            if matches!(r.source, Source::Official(_)) {
                counts.1 += 1;
            } else if is_visible(&r) && !is_expired(&r, now) && !is_removed(&r) {
                counts.0 += 1;
            }
        }
        Ok(counts)
    }

    /// Delete expired user reports in one statement; returns how many were removed.
    pub fn purge_expired(&self, now: i64) -> rusqlite::Result<usize> {
        // TTL per kind, taken from the rules so the two cannot drift apart.
        let ttl_case: String = ReportType::ALL
            .iter()
            .map(|k| format!("WHEN '{}' THEN {} ", k.as_str(), ttl_minutes(*k)))
            .collect();
        let conn = self.lock();
        conn.execute(
            &format!(
                "DELETE FROM reports WHERE source = 'user' \
                 AND ?1 - last_confirmed_minute > CASE kind {ttl_case}END"
            ),
            params![now],
        )
    }

    /// Atomically replace all rows of one official feed. Each incident's id is
    /// derived from (feed, kind, lat, lon); an incident already present keeps
    /// its `created_minute`, and every row's `last_confirmed_minute` is `now`.
    pub fn replace_official(
        &self,
        feed: &str,
        incidents: &[OfficialIncident],
        now: i64,
    ) -> rusqlite::Result<usize> {
        let mut conn = self.lock();
        let tx = conn.transaction()?;
        let source = source_to_db(&Source::Official(feed.to_string()));
        let previous: HashMap<String, i64> = {
            let mut stmt =
                tx.prepare("SELECT id, created_minute FROM reports WHERE source = ?1")?;
            let rows = stmt
                .query_map(params![source], |r| Ok((r.get(0)?, r.get(1)?)))?
                .collect::<rusqlite::Result<_>>()?;
            rows
        };
        tx.execute("DELETE FROM reports WHERE source = ?1", params![source])?;
        let mut seen = HashSet::new();
        for i in incidents {
            let (lat, lon) = (normalize(i.lat), normalize(i.lon));
            let id = official_id(feed, i.kind, lat, lon);
            if !seen.insert(id) {
                continue;
            }
            insert(
                &tx,
                &Report {
                    id,
                    kind: i.kind,
                    lat,
                    lon,
                    created_minute: previous.get(&id.to_string()).copied().unwrap_or(now),
                    last_confirmed_minute: now,
                    still_votes: 0,
                    gone_votes: 0,
                    corroborated: true,
                    source: Source::Official(feed.to_string()),
                },
            )?;
        }
        tx.commit()?;
        Ok(seen.len())
    }

    /// Delete all rows of one official feed; returns how many were removed.
    pub fn clear_official(&self, feed: &str) -> rusqlite::Result<usize> {
        let source = source_to_db(&Source::Official(feed.to_string()));
        self.lock()
            .execute("DELETE FROM reports WHERE source = ?1", params![source])
    }

    /// Delete official rows whose feed is not in `feeds` (e.g. removed from the
    /// config); returns how many rows were removed.
    pub fn retain_official_feeds(&self, feeds: &[&str]) -> rusqlite::Result<usize> {
        let keep: HashSet<String> = feeds
            .iter()
            .map(|f| source_to_db(&Source::Official(f.to_string())))
            .collect();
        let mut conn = self.lock();
        let tx = conn.transaction()?;
        let sources: Vec<String> = {
            let mut stmt =
                tx.prepare("SELECT DISTINCT source FROM reports WHERE source <> 'user'")?;
            let rows = stmt
                .query_map([], |r| r.get(0))?
                .collect::<rusqlite::Result<_>>()?;
            rows
        };
        let mut removed = 0;
        for source in sources.iter().filter(|s| !keep.contains(*s)) {
            removed += tx.execute("DELETE FROM reports WHERE source = ?1", params![source])?;
        }
        tx.commit()?;
        Ok(removed)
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
        s.replace_official("wzdx", &[inc], 50).unwrap();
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
        s.replace_official("wzdx", &[inc(40.7128), inc(40.7129)], 50)
            .unwrap();
        let rows = s.in_tile(t, 100_000).unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows
            .iter()
            .all(|r| r.source == Source::Official("wzdx".into()) && r.corroborated));
        s.replace_official("other", &[inc(40.7130)], 60).unwrap();
        s.replace_official("wzdx", &[inc(40.7128)], 70).unwrap();
        assert_eq!(s.in_tile(t, 100_000).unwrap().len(), 2); // 1 wzdx + 1 other
    }

    fn official(kind: ReportType, lat: f64, lon: f64) -> OfficialIncident {
        OfficialIncident { kind, lat, lon }
    }

    #[test]
    fn secure_delete_is_on() {
        let s = store();
        let v: i64 = s
            .lock()
            .query_row("PRAGMA secure_delete", [], |r| r.get(0))
            .unwrap();
        assert_eq!(v, 1);
    }

    #[test]
    fn purge_respects_per_type_ttl() {
        let s = store();
        s.submit(ReportType::Closed, 40.7128, -74.006, 0).unwrap();
        s.submit(ReportType::Crash, 40.7128, -74.006, 0).unwrap();
        assert_eq!(s.purge_expired(120).unwrap(), 0);
        assert_eq!(s.purge_expired(121).unwrap(), 1); // crash
        assert_eq!(s.purge_expired(240).unwrap(), 0);
        assert_eq!(s.purge_expired(241).unwrap(), 1); // closed
    }

    #[test]
    fn official_ids_stable_and_times_set_across_polls() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let inc = official(ReportType::Closed, 40.7128, -74.006);
        s.replace_official("wzdx", std::slice::from_ref(&inc), 500)
            .unwrap();
        let first = s.in_tile(t, 500).unwrap();
        assert_eq!(first.len(), 1);
        assert_eq!(first[0].created_minute, 500);
        assert_eq!(first[0].last_confirmed_minute, 500);

        s.replace_official("wzdx", std::slice::from_ref(&inc), 505)
            .unwrap();
        let second = s.in_tile(t, 505).unwrap();
        assert_eq!(second.len(), 1);
        assert_eq!(second[0].id, first[0].id);
        assert_eq!(second[0].created_minute, 500); // kept across polls
        assert_eq!(second[0].last_confirmed_minute, 505);
        assert!(matches!(
            s.vote(first[0].id, true, 506).unwrap(),
            VoteOutcome::Recorded
        ));

        // Same incident in another feed gets a different id.
        s.replace_official("other", &[inc], 505).unwrap();
        let ids: Vec<Uuid> = s.in_tile(t, 505).unwrap().iter().map(|r| r.id).collect();
        assert_eq!(ids.len(), 2);
        assert_ne!(ids[0], ids[1]);
    }

    #[test]
    fn duplicate_official_incidents_stored_once() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let inc = official(ReportType::Construction, 40.71281, -74.006);
        let dup = official(ReportType::Construction, 40.7128, -74.006);
        assert_eq!(s.replace_official("wzdx", &[inc, dup], 1).unwrap(), 1);
        assert_eq!(s.in_tile(t, 1).unwrap().len(), 1);
    }

    #[test]
    fn retain_official_feeds_drops_unconfigured() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let inc = |lat| official(ReportType::Closed, lat, -74.006);
        s.replace_official("keep", &[inc(40.7128)], 1).unwrap();
        s.replace_official("gone", &[inc(40.7129)], 1).unwrap();
        s.submit(ReportType::Crash, 40.7130, -74.006, 1).unwrap();
        s.submit(ReportType::Crash, 40.7130, -74.006, 2).unwrap();
        assert_eq!(s.in_tile(t, 2).unwrap().len(), 3);
        assert_eq!(s.retain_official_feeds(&["keep"]).unwrap(), 1);
        let left = s.in_tile(t, 2).unwrap();
        assert_eq!(left.len(), 2);
        assert!(left
            .iter()
            .all(|r| r.source != Source::Official("gone".into())));
        assert_eq!(s.retain_official_feeds(&[]).unwrap(), 1);
        assert_eq!(s.in_tile(t, 2).unwrap().len(), 1); // the user report
    }

    #[test]
    fn clear_official_removes_one_feed() {
        let s = store();
        let t = tile_for(40.7128, -74.006, 12);
        let inc = |lat| official(ReportType::Closed, lat, -74.006);
        s.replace_official("a", &[inc(40.7128)], 1).unwrap();
        s.replace_official("b", &[inc(40.7129)], 1).unwrap();
        assert_eq!(s.clear_official("a").unwrap(), 1);
        let left = s.in_tile(t, 1).unwrap();
        assert_eq!(left.len(), 1);
        assert_eq!(left[0].source, Source::Official("b".into()));
    }

    #[test]
    fn counts_visible_and_official() {
        let s = store();
        assert_eq!(s.counts(100).unwrap(), (0, 0));
        // uncorroborated: not visible
        s.submit(ReportType::Crash, 40.7128, -74.006, 100).unwrap();
        assert_eq!(s.counts(100).unwrap(), (0, 0));
        s.submit(ReportType::Crash, 40.7129, -74.006, 101).unwrap();
        s.submit(ReportType::Police, 40.80, -74.006, 101).unwrap();
        let inc = |lat| official(ReportType::Closed, lat, -74.006);
        s.replace_official("wzdx", &[inc(40.7), inc(40.71)], 101)
            .unwrap();
        assert_eq!(s.counts(101).unwrap(), (1, 2));
        // expired user reports no longer count; official ones do not expire
        assert_eq!(s.counts(101 + 121).unwrap(), (0, 2));
    }
}
