use crate::reports::model::ReportType;

/// An incident imported from an official feed.
#[derive(Debug, Clone)]
pub struct OfficialIncident {
    pub kind: ReportType,
    pub lat: f64,
    pub lon: f64,
}

pub mod ibi511;
pub mod wzdx;

use crate::config::FeedConfig;
use crate::reports::store::ReportStore;
use anyhow::Context;
use async_trait::async_trait;
use serde::Serialize;
use std::sync::Arc;

/// In-memory health of one feed for the status page; reset on restart.
#[derive(Clone, Debug, Serialize)]
pub struct FeedHealth {
    pub name: String,
    pub kind: String,
    pub last_attempt_minute: Option<i64>,
    pub last_ok: Option<bool>,
    pub last_success_minute: Option<i64>,
    /// Incidents currently held from this feed.
    pub incidents: usize,
    /// Start of the 24-hour staleness clock: the last success, or startup.
    #[serde(skip)]
    pub stale_clock: i64,
}

impl FeedHealth {
    pub fn new(name: impl Into<String>, kind: impl Into<String>, started: i64) -> Self {
        Self {
            name: name.into(),
            kind: kind.into(),
            last_attempt_minute: None,
            last_ok: None,
            last_success_minute: None,
            incidents: 0,
            stale_clock: started,
        }
    }
}

#[async_trait]
pub trait FeedAdapter: Send + Sync {
    fn name(&self) -> &str;
    async fn fetch(&self) -> anyhow::Result<Vec<OfficialIncident>>;
}

/// Build adapters for the configured feeds; an unknown `kind` is an error.
pub fn adapters_from_config(feeds: &[FeedConfig]) -> anyhow::Result<Vec<Box<dyn FeedAdapter>>> {
    feeds
        .iter()
        .map(|f| match f.kind.as_str() {
            "wzdx" => Ok(Box::new(wzdx::WzdxFeed::new(
                f.name.clone(),
                f.url.clone(),
                f.api_key.clone(),
            )?) as Box<dyn FeedAdapter>),
            "ibi511" => {
                let key = f
                    .api_key
                    .clone()
                    .with_context(|| format!("feed {} (kind ibi511) needs an api_key", f.name))?;
                Ok(
                    Box::new(ibi511::Ibi511Feed::new(f.name.clone(), f.url.clone(), key)?)
                        as Box<dyn FeedAdapter>,
                )
            }
            other => anyhow::bail!("unknown feed kind {other:?} for feed {}", f.name),
        })
        .collect()
}

/// A feed with no successful fetch for this long has its rows dropped.
pub const STALE_AFTER_MINUTES: i64 = 1440;

/// Whether a feed last fetched successfully at `last_success` is stale at `now`.
pub fn feed_is_stale(last_success: i64, now: i64) -> bool {
    now - last_success >= STALE_AFTER_MINUTES
}

/// Fetch one feed and replace its rows; returns the number of incidents
/// stored (after duplicates are merged) when both steps succeeded. On failure the last good rows are kept.
/// Only the feed name is logged: URLs may contain API keys.
pub async fn poll_once(
    adapter: &dyn FeedAdapter,
    store: Arc<ReportStore>,
    now: i64,
) -> Option<usize> {
    let incidents = match adapter.fetch().await {
        Ok(incidents) => incidents,
        Err(_) => {
            eprintln!("feed {} fetch failed", adapter.name());
            return None;
        }
    };
    let name = adapter.name().to_string();
    match tokio::task::spawn_blocking(move || store.replace_official(&name, &incidents, now)).await
    {
        Ok(Ok(stored)) => Some(stored),
        _ => {
            eprintln!("feed {} store failed", adapter.name());
            None
        }
    }
}

/// Poll one feed and record the outcome in `health`. A feed that has not
/// succeeded for `STALE_AFTER_MINUTES` (counted from `health.stale_clock`)
/// has its rows dropped so stale official incidents do not linger.
pub async fn poll_feed(
    adapter: &dyn FeedAdapter,
    store: Arc<ReportStore>,
    now: i64,
    health: &mut FeedHealth,
) {
    health.last_attempt_minute = Some(now);
    if let Some(count) = poll_once(adapter, store.clone(), now).await {
        health.last_ok = Some(true);
        health.last_success_minute = Some(now);
        health.incidents = count;
        health.stale_clock = now;
        return;
    }
    health.last_ok = Some(false);
    if feed_is_stale(health.stale_clock, now) {
        let name = adapter.name().to_string();
        match tokio::task::spawn_blocking(move || store.clear_official(&name)).await {
            Ok(Ok(_)) => health.incidents = 0,
            _ => eprintln!("feed {} clear failed", adapter.name()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geo::tile_for;
    use crate::reports::model::ReportType;
    use std::sync::{Arc, Mutex};

    struct FakeFeed(Mutex<Vec<anyhow::Result<Vec<OfficialIncident>>>>);

    #[async_trait]
    impl FeedAdapter for FakeFeed {
        fn name(&self) -> &str {
            "fake"
        }
        async fn fetch(&self) -> anyhow::Result<Vec<OfficialIncident>> {
            self.0.lock().unwrap().remove(0)
        }
    }

    fn inc(lon: f64) -> OfficialIncident {
        OfficialIncident {
            kind: ReportType::Closed,
            lat: 47.6,
            lon,
        }
    }

    fn fake(results: Vec<anyhow::Result<Vec<OfficialIncident>>>) -> FakeFeed {
        FakeFeed(Mutex::new(results))
    }

    #[tokio::test]
    async fn failed_fetch_keeps_last_good() {
        let feed = fake(vec![
            Ok(vec![inc(-122.33), inc(-122.331)]),
            Err(anyhow::anyhow!("down")),
        ]);
        let store = Arc::new(ReportStore::open(":memory:").unwrap());
        let tile = tile_for(47.6, -122.33, 12);
        assert_eq!(poll_once(&feed, store.clone(), 1000).await, Some(2));
        assert_eq!(store.in_tile(tile, 1000).unwrap().len(), 2);
        assert_eq!(poll_once(&feed, store.clone(), 1005).await, None);
        assert_eq!(store.in_tile(tile, 1005).unwrap().len(), 2);
    }

    #[tokio::test]
    async fn health_tracks_attempts() {
        let feed = fake(vec![
            Ok(vec![inc(-122.33), inc(-122.331)]),
            Err(anyhow::anyhow!("down")),
        ]);
        let store = Arc::new(ReportStore::open(":memory:").unwrap());
        let mut h = FeedHealth::new("fake", "wzdx", 0);
        assert_eq!((h.last_attempt_minute, h.last_ok), (None, None));
        poll_feed(&feed, store.clone(), 10, &mut h).await;
        assert_eq!(h.last_attempt_minute, Some(10));
        assert_eq!(h.last_ok, Some(true));
        assert_eq!(h.incidents, 2);
        assert_eq!(h.last_success_minute, Some(10));
        poll_feed(&feed, store.clone(), 15, &mut h).await;
        assert_eq!(h.last_attempt_minute, Some(15));
        assert_eq!(h.last_ok, Some(false));
        assert_eq!(h.incidents, 2);
        assert_eq!(h.last_success_minute, Some(10));
    }

    #[tokio::test]
    async fn health_counts_incidents_after_dedup() {
        // Two incidents that round to the same place are stored once.
        let feed = fake(vec![Ok(vec![inc(-122.33), inc(-122.330001)])]);
        let store = Arc::new(ReportStore::open(":memory:").unwrap());
        let mut h = FeedHealth::new("fake", "wzdx", 0);
        poll_feed(&feed, store.clone(), 10, &mut h).await;
        assert_eq!(h.incidents, 1);
    }

    #[test]
    fn stale_after_a_day_without_success() {
        assert!(!feed_is_stale(0, 1439));
        assert!(feed_is_stale(0, 1440));
        assert!(feed_is_stale(100, 100 + STALE_AFTER_MINUTES + 5));
    }

    #[tokio::test]
    async fn rows_dropped_after_a_day_of_failures() {
        let feed = fake(vec![
            Ok(vec![inc(-122.33)]),
            Err(anyhow::anyhow!("down")),
            Err(anyhow::anyhow!("down")),
            Ok(vec![inc(-122.33)]),
        ]);
        let store = Arc::new(ReportStore::open(":memory:").unwrap());
        let tile = tile_for(47.6, -122.33, 12);
        let mut health = FeedHealth::new("fake", "wzdx", 0);
        poll_feed(&feed, store.clone(), 10, &mut health).await;
        assert_eq!(health.stale_clock, 10);
        poll_feed(&feed, store.clone(), 1000, &mut health).await;
        assert_eq!(store.in_tile(tile, 1000).unwrap().len(), 1);
        poll_feed(&feed, store.clone(), 1450, &mut health).await;
        assert!(store.in_tile(tile, 1450).unwrap().is_empty());
        assert_eq!(health.stale_clock, 10);
        assert_eq!(health.incidents, 0);
        poll_feed(&feed, store.clone(), 1455, &mut health).await;
        assert_eq!(store.in_tile(tile, 1455).unwrap().len(), 1);
        assert_eq!(health.stale_clock, 1455);
    }

    #[test]
    fn unknown_feed_kind_rejected() {
        let cfg = FeedConfig {
            kind: "carrier-pigeon".into(),
            name: "x".into(),
            url: "http://example.invalid".into(),
            api_key: None,
        };
        assert!(adapters_from_config(&[cfg]).is_err());
    }

    #[test]
    fn wzdx_kind_accepted() {
        let cfg = FeedConfig {
            kind: "wzdx".into(),
            name: "x".into(),
            url: "http://example.invalid".into(),
            api_key: None,
        };
        assert_eq!(adapters_from_config(&[cfg]).unwrap().len(), 1);
    }
}
