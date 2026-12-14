use std::sync::atomic::{AtomicI64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

/// Source of "minutes since Unix epoch", injectable so tests control time.
pub trait Clock: Send + Sync {
    fn now_minute(&self) -> i64;
}

pub struct SystemClock;

impl Clock for SystemClock {
    fn now_minute(&self) -> i64 {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        (secs / 60) as i64
    }
}

/// Test clock whose time is set explicitly.
pub struct FixedClock(pub AtomicI64);

impl FixedClock {
    pub fn new(m: i64) -> Self {
        FixedClock(AtomicI64::new(m))
    }

    pub fn set(&self, m: i64) {
        self.0.store(m, Ordering::SeqCst);
    }
}

impl Clock for FixedClock {
    fn now_minute(&self) -> i64 {
        self.0.load(Ordering::SeqCst)
    }
}
