use crate::reports::model::ReportType;

/// An incident imported from an official feed.
#[derive(Debug, Clone)]
pub struct OfficialIncident {
    pub kind: ReportType,
    pub lat: f64,
    pub lon: f64,
}

pub mod wzdx;

use crate::config::FeedConfig;
use crate::reports::store::ReportStore;
use async_trait::async_trait;
use std::sync::Arc;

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

/// Fetch one feed and replace its rows; returns whether both steps succeeded.
/// On failure the last good rows are kept. Only the feed name is logged: URLs
/// may contain API keys.
pub async fn poll_once(adapter: &dyn FeedAdapter, store: Arc<ReportStore>, now: i64) -> bool {
    let incidents = match adapter.fetch().await {
        Ok(incidents) => incidents,
        Err(_) => {
            eprintln!("feed {} fetch failed", adapter.name());
            return false;
        }
    };
    let name = adapter.name().to_string();
    match tokio::task::spawn_blocking(move || store.replace_official(&name, &incidents, now)).await
    {
        Ok(Ok(())) => true,
        _ => {
            eprintln!("feed {} store failed", adapter.name());
            false
        }
    }
}

/// Poll one feed, tracking its last successful fetch. A feed that has not
/// succeeded for `STALE_AFTER_MINUTES` has its rows dropped so stale official
/// incidents do not linger.
pub async fn poll_feed(
    adapter: &dyn FeedAdapter,
    store: Arc<ReportStore>,
    now: i64,
    last_success: &mut i64,
) {
    if poll_once(adapter, store.clone(), now).await {
        *last_success = now;
    } else if feed_is_stale(*last_success, now) {
        let name = adapter.name().to_string();
        match tokio::task::spawn_blocking(move || store.clear_official(&name)).await {
            Ok(Ok(_)) => {}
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
        assert!(poll_once(&feed, store.clone(), 1000).await);
        assert_eq!(store.in_tile(tile, 1000).unwrap().len(), 2);
        assert!(!poll_once(&feed, store.clone(), 1005).await);
        assert_eq!(store.in_tile(tile, 1005).unwrap().len(), 2);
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
        let mut last_success = 0;
        poll_feed(&feed, store.clone(), 10, &mut last_success).await;
        assert_eq!(last_success, 10);
        poll_feed(&feed, store.clone(), 1000, &mut last_success).await;
        assert_eq!(store.in_tile(tile, 1000).unwrap().len(), 1);
        poll_feed(&feed, store.clone(), 1450, &mut last_success).await;
        assert!(store.in_tile(tile, 1450).unwrap().is_empty());
        assert_eq!(last_success, 10);
        poll_feed(&feed, store.clone(), 1455, &mut last_success).await;
        assert_eq!(store.in_tile(tile, 1455).unwrap().len(), 1);
        assert_eq!(last_success, 1455);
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
