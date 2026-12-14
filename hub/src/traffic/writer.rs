//! One writer cycle: diff the currently published speeds against the edges
//! written last cycle, and update `traffic.tar` in place.

use super::file::{encode_speed, TrafficFile};
use super::{EdgeRef, SegmentIndex};
use crate::speeds::SegmentId;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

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
}

#[cfg(test)]
mod tests {
    use super::*;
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
