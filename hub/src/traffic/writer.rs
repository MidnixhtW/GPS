//! One writer cycle: diff the currently published speeds against the edges
//! written last cycle, and update `traffic.tar` in place.

use super::file::{clear_file, encode_speed, TrafficFile};
use super::{EdgeRef, SegmentIndex};
use crate::clock::Clock;
use crate::speeds::{SegmentId, SpeedAggregator};
use crate::status::StatusState;
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub struct TrafficWriter {
    file: TrafficFile,
    index: Arc<SegmentIndex>,
    last: HashSet<EdgeRef>,
}

impl TrafficWriter {
    /// Take over the file and zero every slot: speeds left from a previous
    /// run are stale and must never be routed on.
    pub fn new(mut file: TrafficFile, index: Arc<SegmentIndex>) -> Self {
        file.clear_all();
        if let Err(e) = file.flush() {
            eprintln!("traffic file flush failed: {e}");
        }
        Self {
            file,
            index,
            last: HashSet::new(),
        }
    }

    /// Write `published` speeds (segments not in the index are skipped),
    /// reset edges written last cycle but not published now, stamp touched
    /// tiles and flush. Returns the number of edges currently set.
    pub fn apply(&mut self, published: &[(SegmentId, f64)], unix_secs: u64) -> usize {
        let now: HashMap<EdgeRef, u64> = published
            .iter()
            .filter_map(|(seg, kmh)| self.index.get(*seg).map(|i| (i.edge, encode_speed(*kmh))))
            .collect();
        let mut touched = HashSet::new();
        for (&edge, &word) in &now {
            self.file.set(edge, word);
            touched.insert(edge.tile_id);
        }
        for &edge in self.last.difference(&now.keys().copied().collect()) {
            self.file.set(edge, 0);
            touched.insert(edge.tile_id);
        }
        for tile in touched {
            self.file.touch(tile, unix_secs);
        }
        if let Err(e) = self.file.flush() {
            eprintln!("traffic file flush failed: {e}");
        }
        self.last = now.into_keys().collect();
        self.last.len()
    }

    pub fn file(&self) -> &TrafficFile {
        &self.file
    }

    /// Zero every slot and wait for the flush: once the hub stops, nobody
    /// updates these speeds, so Valhalla must not keep routing on them.
    pub fn stop(mut self) {
        self.file.clear_all();
        if let Err(e) = self.file.flush_sync() {
            eprintln!("traffic file flush failed: {e}");
        }
    }
}

fn unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

/// Run one writer step off the async workers. If it panics the writer is
/// lost with it, so reopen the file and zero it: Valhalla must not keep
/// routing on the last speeds written. Returns `None` in that case.
pub(crate) async fn cycle<F>(
    mut writer: TrafficWriter,
    path: PathBuf,
    step: F,
) -> Option<(TrafficWriter, usize)>
where
    F: FnOnce(&mut TrafficWriter) -> usize + Send + 'static,
{
    match tokio::task::spawn_blocking(move || {
        let n = step(&mut writer);
        (writer, n)
    })
    .await
    {
        Ok(done) => Some(done),
        Err(_) => {
            let cleared = tokio::task::spawn_blocking(move || clear_file(&path)).await;
            if matches!(cleared, Ok(Ok(()))) {
                eprintln!("traffic writer stopped; live speeds cleared");
            } else {
                eprintln!("traffic writer stopped; clearing live speeds failed");
            }
            None
        }
    }
}

/// The writer loop: every `interval`, write the published speeds into the
/// traffic file. When `stop` fires (or its sender is dropped) every slot is
/// zeroed and flushed before this returns, so a hub that shuts down cleanly
/// leaves no live speeds behind in the router.
pub async fn run(
    mut writer: TrafficWriter,
    path: PathBuf,
    speeds: Arc<SpeedAggregator>,
    clock: Arc<dyn Clock>,
    status: Arc<StatusState>,
    interval: Duration,
    mut stop: tokio::sync::oneshot::Receiver<()>,
) {
    let set_enabled = |on: bool| {
        status
            .traffic
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .enabled = on;
    };
    set_enabled(true);
    let mut tick = tokio::time::interval(interval);
    loop {
        tokio::select! {
            _ = &mut stop => break,
            _ = tick.tick() => {}
        }
        let now = clock.now_minute();
        let published = speeds.published(now);
        let secs = unix_secs();
        let Some((w, edges_set)) =
            cycle(writer, path.clone(), move |w| w.apply(&published, secs)).await
        else {
            set_enabled(false);
            return;
        };
        writer = w;
        let mut t = status.traffic.lock().unwrap_or_else(|e| e.into_inner());
        t.last_write_minute = Some(now);
        t.edges_set = edges_set;
    }
    set_enabled(false);
    if tokio::task::spawn_blocking(move || writer.stop())
        .await
        .is_err()
    {
        let _ = tokio::task::spawn_blocking(move || clear_file(&path)).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock::FixedClock;
    use crate::speeds::SpeedAggregator;
    use crate::status::StatusState;
    use std::time::Duration;

    const A: SegmentId = SegmentId {
        way_id: 100,
        index: 0,
    };
    const A_EDGE: EdgeRef = EdgeRef {
        tile_id: 21784,
        local: 1,
    };

    #[test]
    fn stop_clears_every_slot() {
        let f = synthetic_tar(&[(21784, 12)]);
        let ix = Arc::new(SegmentIndex::parse(CSV).unwrap());
        let mut w = TrafficWriter::new(TrafficFile::open(f.path()).unwrap(), ix);
        w.apply(&[(A, 40.0)], 1_797_000_000);
        w.stop();
        assert_eq!(TrafficFile::open(f.path()).unwrap().get(A_EDGE), 0);
    }

    #[tokio::test]
    async fn panicked_cycle_clears_the_file() {
        let f = synthetic_tar(&[(21784, 12)]);
        let ix = Arc::new(SegmentIndex::parse(CSV).unwrap());
        let mut w = TrafficWriter::new(TrafficFile::open(f.path()).unwrap(), ix);
        w.apply(&[(A, 40.0)], 1_797_000_000);
        assert_eq!(
            TrafficFile::open(f.path()).unwrap().get(A_EDGE),
            encode_speed(40.0)
        );
        let r = cycle(w, f.path().to_path_buf(), |_| panic!("writer bug")).await;
        assert!(r.is_none());
        assert_eq!(TrafficFile::open(f.path()).unwrap().get(A_EDGE), 0);
    }

    #[tokio::test]
    async fn run_writes_then_clears_on_stop() {
        let f = synthetic_tar(&[(21784, 12)]);
        let ix = Arc::new(SegmentIndex::parse(CSV).unwrap());
        let w = TrafficWriter::new(TrafficFile::open(f.path()).unwrap(), ix);
        let speeds = Arc::new(SpeedAggregator::default());
        for v in [30.0, 40.0, 50.0] {
            speeds.add(A, v, 1000).unwrap();
        }
        let status = Arc::new(StatusState::new(None, 1000, Vec::new()));
        let (stop, stopped) = tokio::sync::oneshot::channel();
        let task = tokio::spawn(run(
            w,
            f.path().to_path_buf(),
            speeds,
            Arc::new(FixedClock::new(1000)),
            status.clone(),
            Duration::from_millis(10),
            stopped,
        ));
        let mut waited = 0;
        while status.traffic.lock().unwrap().edges_set != 1 {
            assert!(waited < 500, "writer never ran");
            tokio::time::sleep(Duration::from_millis(10)).await;
            waited += 1;
        }
        assert!(status.traffic.lock().unwrap().enabled);
        assert_eq!(
            TrafficFile::open(f.path()).unwrap().get(A_EDGE),
            encode_speed(40.0)
        );
        stop.send(()).unwrap();
        task.await.unwrap();
        assert_eq!(TrafficFile::open(f.path()).unwrap().get(A_EDGE), 0);
        assert!(!status.traffic.lock().unwrap().enabled);
    }
    use crate::traffic::file::tests::synthetic_tar;
    use crate::traffic::TEST_CSV as CSV;

    #[test]
    fn writer_clears_stale_slots_on_start() {
        let f = synthetic_tar(&[(21784, 12)]);
        {
            let mut t = TrafficFile::open(f.path()).unwrap();
            t.set(
                EdgeRef {
                    tile_id: 21784,
                    local: 5,
                },
                12345,
            );
            t.flush().unwrap();
        }
        let w = TrafficWriter::new(
            TrafficFile::open(f.path()).unwrap(),
            Arc::new(SegmentIndex::parse(CSV).unwrap()),
        );
        assert_eq!(
            w.file().get(EdgeRef {
                tile_id: 21784,
                local: 5
            }),
            0
        );
        // and the zeroes reached the file itself
        assert_eq!(
            TrafficFile::open(f.path()).unwrap().get(EdgeRef {
                tile_id: 21784,
                local: 5
            }),
            0
        );
    }

    #[test]
    fn writer_sets_and_unsets() {
        let f = synthetic_tar(&[(21784, 12)]);
        let ix = Arc::new(SegmentIndex::parse(CSV).unwrap());
        let mut w = TrafficWriter::new(TrafficFile::open(f.path()).unwrap(), ix);
        let a = SegmentId {
            way_id: 100,
            index: 0,
        };
        let b = SegmentId {
            way_id: 102,
            index: 0,
        };
        let unknown = SegmentId {
            way_id: 999,
            index: 0,
        };
        assert_eq!(
            w.apply(&[(a, 40.0), (b, 1.0), (unknown, 50.0)], 1_797_000_000),
            2
        );
        assert_eq!(
            w.file().get(EdgeRef {
                tile_id: 21784,
                local: 1
            }),
            encode_speed(40.0)
        );
        assert_eq!(
            w.file().get(EdgeRef {
                tile_id: 21784,
                local: 11
            }),
            encode_speed(2.0)
        );
        assert_eq!(w.apply(&[(b, 60.0)], 1_797_000_120), 1);
        assert_eq!(
            w.file().get(EdgeRef {
                tile_id: 21784,
                local: 1
            }),
            0
        );
        // reopening the file shows the bytes reached disk
        assert_eq!(
            TrafficFile::open(f.path()).unwrap().get(EdgeRef {
                tile_id: 21784,
                local: 11
            }),
            encode_speed(60.0)
        );
    }
}
