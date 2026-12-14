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

/// Fetch one feed and replace its rows. On failure the last good rows are kept.
/// Only the feed name is logged: URLs may contain API keys.
pub async fn poll_once(adapter: &dyn FeedAdapter, store: &ReportStore) {
    match adapter.fetch().await {
        Ok(incidents) => {
            // Short synchronous SQLite transaction on the store's std Mutex; nothing is
            // held across an .await, so running it inline is fine.
            if store.replace_official(adapter.name(), &incidents).is_err() {
                eprintln!("feed {} store failed", adapter.name());
            }
        }
        Err(_) => eprintln!("feed {} fetch failed", adapter.name()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geo::tile_for;
    use crate::reports::model::ReportType;
    use std::sync::Mutex;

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

    #[tokio::test]
    async fn failed_fetch_keeps_last_good() {
        let inc = |lon| OfficialIncident {
            kind: ReportType::Closed,
            lat: 47.6,
            lon,
        };
        let feed = FakeFeed(Mutex::new(vec![
            Ok(vec![inc(-122.33), inc(-122.331)]),
            Err(anyhow::anyhow!("down")),
        ]));
        let store = ReportStore::open(":memory:").unwrap();
        let tile = tile_for(47.6, -122.33, 12);
        poll_once(&feed, &store).await;
        assert_eq!(store.in_tile(tile, 1000).unwrap().len(), 2);
        poll_once(&feed, &store).await;
        assert_eq!(store.in_tile(tile, 1000).unwrap().len(), 2);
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
