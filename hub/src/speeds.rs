//! In-memory speed aggregation. Only per-minute (count, sum) buckets are kept,
//! never individual reports.

use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

pub const MAX_SPEED_KMH: f64 = 200.0;
pub const WINDOW_MIN: i64 = 15;
pub const MIN_REPORTS: u32 = 3;

#[derive(Hash, Eq, PartialEq, Clone, Copy, Debug, PartialOrd, Ord, Serialize, Deserialize)]
pub struct SegmentId {
    pub way_id: u64,
    pub index: u32,
}

/// A stable segment key (`pn-seg-v1`, spec §6.4): 16 lowercase hex characters on the wire.
#[derive(Hash, Eq, PartialEq, Clone, Copy, Debug, PartialOrd, Ord)]
pub struct SegmentKey(pub u64);

impl SegmentKey {
    /// Exactly 16 lowercase hex characters; anything else is not a key.
    pub fn parse(s: &str) -> Option<Self> {
        (s.len() == 16 && s.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)))
            .then(|| u64::from_str_radix(s, 16).ok().map(Self))
            .flatten()
    }

    pub fn hex(self) -> String {
        format!("{:016x}", self.0)
    }
}

/// How the hub names a segment it keeps speeds for: its key, or for a row of an old bundle build without keys, its
/// `(way_id, index)`.
#[derive(Hash, Eq, PartialEq, Clone, Copy, Debug, PartialOrd, Ord)]
pub enum SegRef {
    Key(SegmentKey),
    Legacy(SegmentId),
}

/// The reported speed is NaN, infinite, negative, or above `MAX_SPEED_KMH`.
#[derive(Debug, PartialEq, Eq)]
pub struct SpeedRejected;

type Bucket = (i64, u32, f64); // (minute, count, sum)

#[derive(Default)]
pub struct SpeedAggregator {
    segments: Mutex<HashMap<SegRef, VecDeque<Bucket>>>,
}

impl SpeedAggregator {
    pub fn add(&self, seg: SegRef, speed_kmh: f64, now: i64) -> Result<(), SpeedRejected> {
        self.add_capped(seg, speed_kmh, MAX_SPEED_KMH, now)
    }

    /// Like `add`, with a per-segment cap (the road class limit).
    pub fn add_capped(
        &self,
        seg: SegRef,
        speed_kmh: f64,
        max_kmh: f64,
        now: i64,
    ) -> Result<(), SpeedRejected> {
        if !speed_kmh.is_finite() || !(0.0..=max_kmh.min(MAX_SPEED_KMH)).contains(&speed_kmh) {
            return Err(SpeedRejected);
        }
        let mut map = self.segments.lock().unwrap();
        let buckets = map.entry(seg).or_default();
        match buckets.back_mut() {
            Some(b) if b.0 == now => {
                b.1 += 1;
                b.2 += speed_kmh;
            }
            Some(b) if b.0 > now => {
                // Out-of-order minute (clock skew): keep the deque sorted.
                let pos = buckets.partition_point(|b| b.0 < now);
                if buckets.get(pos).is_some_and(|b| b.0 == now) {
                    buckets[pos].1 += 1;
                    buckets[pos].2 += speed_kmh;
                } else {
                    buckets.insert(pos, (now, 1, speed_kmh));
                }
            }
            _ => buckets.push_back((now, 1, speed_kmh)),
        }
        Ok(())
    }

    /// Segments with at least `MIN_REPORTS` reports in minutes `now - WINDOW_MIN`
    /// through `now` inclusive, with their mean speed.
    pub fn published(&self, now: i64) -> Vec<(SegRef, f64)> {
        let map = self.segments.lock().unwrap();
        map.iter()
            .filter_map(|(seg, buckets)| mean_if_published(buckets, now).map(|v| (*seg, v)))
            .collect()
    }

    /// `published`, restricted to `candidates`; `is_candidate` must answer
    /// membership in `candidates` cheaply. Walks whichever side is smaller:
    /// the candidates (a dense tile) or the segments that have reports
    /// (usually few), so the cost under the lock stays small.
    pub fn published_among(
        &self,
        candidates: &[SegRef],
        is_candidate: impl Fn(&SegRef) -> bool,
        now: i64,
    ) -> Vec<(SegRef, f64)> {
        let map = self.segments.lock().unwrap();
        if map.len() < candidates.len() {
            map.iter()
                .filter(|(seg, _)| is_candidate(seg))
                .filter_map(|(seg, buckets)| mean_if_published(buckets, now).map(|v| (*seg, v)))
                .collect()
        } else {
            candidates
                .iter()
                .filter_map(|seg| {
                    let buckets = map.get(seg)?;
                    mean_if_published(buckets, now).map(|v| (*seg, v))
                })
                .collect()
        }
    }

    /// Drop buckets older than the window, and segments left empty.
    pub fn prune(&self, now: i64) {
        let mut map = self.segments.lock().unwrap();
        map.retain(|_, buckets| {
            while buckets.front().is_some_and(|b| b.0 < now - WINDOW_MIN) {
                buckets.pop_front();
            }
            !buckets.is_empty()
        });
    }

    #[cfg(test)]
    fn segment_count(&self) -> usize {
        self.segments.lock().unwrap().len()
    }
}

/// Mean speed when at least `MIN_REPORTS` reports fall in the window.
fn mean_if_published(buckets: &VecDeque<Bucket>, now: i64) -> Option<f64> {
    let (count, sum) = buckets
        .iter()
        .filter(|b| b.0 >= now - WINDOW_MIN && b.0 <= now)
        .fold((0u32, 0.0f64), |(c, s), b| (c + b.1, s + b.2));
    (count >= MIN_REPORTS).then(|| sum / f64::from(count))
}

#[cfg(test)]
mod tests {
    use super::*;

    const S: SegRef = SegRef::Key(SegmentKey(1));

    #[test]
    fn keys_parse_strictly() {
        assert_eq!(SegmentKey::parse("00000000000000ff"), Some(SegmentKey(255)));
        assert_eq!(SegmentKey(255).hex(), "00000000000000ff");
        for bad in ["00000000000000FF", "ff", "00000000000000fff", "+0000000000000ff", "g000000000000000", ""] {
            assert_eq!(SegmentKey::parse(bad), None, "{bad}");
        }
    }

    #[test]
    fn needs_three_reports() {
        let a = SpeedAggregator::default();
        a.add(S, 30.0, 100).unwrap();
        a.add(S, 40.0, 101).unwrap();
        assert!(a.published(101).is_empty());
        a.add(S, 50.0, 102).unwrap();
        assert_eq!(a.published(102), vec![(S, 40.0)]);
    }

    #[test]
    fn old_reports_leave_the_window() {
        let a = SpeedAggregator::default();
        for v in [30.0, 40.0, 50.0] {
            a.add(S, v, 100).unwrap();
        }
        assert_eq!(a.published(115), vec![(S, 40.0)]);
        assert!(a.published(116).is_empty());
    }

    #[test]
    fn rejects_impossible_speeds() {
        let a = SpeedAggregator::default();
        for v in [f64::NAN, f64::INFINITY, f64::NEG_INFINITY, -1.0, 200.1] {
            assert!(a.add(S, v, 0).is_err(), "{v} should be rejected");
        }
        assert_eq!(a.segment_count(), 0);
        a.add(S, 0.0, 0).unwrap();
        a.add(S, 200.0, 0).unwrap();
    }

    #[test]
    fn prune_frees_memory() {
        let a = SpeedAggregator::default();
        a.add(S, 30.0, 0).unwrap();
        assert_eq!(a.segment_count(), 1);
        a.prune(100);
        assert_eq!(a.segment_count(), 0);
    }

    #[test]
    fn same_minute_reports_share_one_bucket() {
        let a = SpeedAggregator::default();
        for _ in 0..3 {
            a.add(S, 60.0, 5).unwrap();
        }
        let m = a.segments.lock().unwrap();
        assert_eq!(m[&S].len(), 1);
    }

    #[test]
    fn capped_add_and_published_for() {
        let a = SpeedAggregator::default();
        let t = SegRef::Legacy(SegmentId {
            way_id: 2,
            index: 0,
        });
        assert!(a.add_capped(S, 81.0, 80.0, 0).is_err());
        assert!(a.add_capped(S, 250.0, 300.0, 0).is_err()); // global cap still applies
        for v in [30.0, 40.0, 50.0] {
            a.add_capped(S, v, 80.0, 0).unwrap();
            a.add(t, v, 0).unwrap();
        }
        let nine = SegRef::Key(SegmentKey(9));
        let only_s = |x: &SegRef| *x == S;
        assert_eq!(a.published_among(&[S], only_s, 0), vec![(S, 40.0)]);
        assert!(a.published_among(&[nine], |x| *x == nine, 0).is_empty());
        assert!(a.published_among(&[S], only_s, 16).is_empty());
        // More candidates than stored segments: the stored side is walked
        // and filtered by membership instead.
        let many: Vec<SegRef> = (0..50).map(|i| SegRef::Key(SegmentKey(1000 + i))).chain([S]).collect();
        let in_many = |x: &SegRef| many.contains(x);
        assert_eq!(a.published_among(&many, in_many, 0), vec![(S, 40.0)]);
    }
}
