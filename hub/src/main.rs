use hub::api::AppState;
use hub::clock::{Clock, SystemClock};
use hub::config::Config;
use hub::feeds::{adapters_from_config, poll_feed, FeedHealth};
use hub::ratelimit::RateLimiter;
use hub::reports::store::ReportStore;
use hub::speeds::SpeedAggregator;
use hub::status::{load_build_info, StatusState};
use hub::traffic::file::TrafficFile;
use hub::traffic::writer::TrafficWriter;
use hub::traffic::SegmentIndex;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const DEFAULT_CONFIG: &str = "/etc/private-nav/hub.toml";
const FEED_POLL_INTERVAL: Duration = Duration::from_secs(300);
const MAINTENANCE_INTERVAL: Duration = Duration::from_secs(60);

fn config_path() -> Result<PathBuf, String> {
    let mut args = std::env::args().skip(1);
    let mut path = PathBuf::from(DEFAULT_CONFIG);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--config" => {
                path = args
                    .next()
                    .map(PathBuf::from)
                    .ok_or("--config needs a path")?;
            }
            other => {
                return Err(format!(
                    "unknown argument {other:?}; usage: hub [--config <path>]"
                ))
            }
        }
    }
    Ok(path)
}

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };
    #[cfg(unix)]
    let term = async {
        if let Ok(mut s) = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            s.recv().await;
        } else {
            std::future::pending::<()>().await;
        }
    };
    #[cfg(not(unix))]
    let term = std::future::pending::<()>();
    tokio::select! {
        _ = ctrl_c => {},
        _ = term => {},
    }
}

/// Load the segment index (an error here stops startup: the operator asked
/// for it) and open the traffic file. A traffic file that does not match the
/// index disables only the writer; the index still sets speed limits.
fn load_traffic(
    config: &Config,
) -> anyhow::Result<(Option<Arc<SegmentIndex>>, Option<TrafficWriter>)> {
    let Some(t) = &config.traffic else {
        return Ok((None, None));
    };
    let index = Arc::new(SegmentIndex::load(Path::new(&t.segments))?);
    let file = TrafficFile::open(Path::new(&t.file)).and_then(|f| f.validate(&index).map(|()| f));
    let writer = match file {
        Ok(f) => Some(TrafficWriter::new(f, index.clone())),
        Err(_) => {
            eprintln!("traffic data does not match segment index; traffic writing disabled");
            None
        }
    };
    Ok((Some(index), writer))
}

fn unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

async fn run() -> anyhow::Result<()> {
    let path = config_path().map_err(anyhow::Error::msg)?;
    let config = hub::config::load(&path)?;
    let adapters = adapters_from_config(&config.feeds)?;
    let reports = Arc::new(ReportStore::open(&config.database)?);
    // Drop official rows left by feeds that are no longer configured.
    let feed_names: Vec<&str> = config.feeds.iter().map(|f| f.name.as_str()).collect();
    reports.retain_official_feeds(&feed_names)?;
    let speeds = Arc::new(SpeedAggregator::default());
    let clock: Arc<dyn Clock> = Arc::new(SystemClock);
    let build = config
        .map
        .as_ref()
        .map(|m| load_build_info(Path::new(&m.build_info)))
        .transpose()?;
    let (segments, writer) = load_traffic(&config)?;
    let started = clock.now_minute();
    let feed_health = config
        .feeds
        .iter()
        .map(|f| FeedHealth::new(f.name.clone(), f.kind.clone(), started))
        .collect();
    let status = Arc::new(StatusState::new(build, started, feed_health));
    let listener = tokio::net::TcpListener::bind(&config.listen).await?;

    println!("{} listening on {}", config.name, listener.local_addr()?);

    // Poll official feeds, one after another, every 5 minutes (and once at startup).
    // A feed with no successful fetch for a day has its rows dropped; the clock
    // for that starts at startup, so rows kept from a previous run get a day too.
    // Health lives in `status.feeds` (same order as the adapters); each entry
    // is cloned out, updated across the poll and written back, so the lock is
    // never held across an await.
    {
        let reports = reports.clone();
        let clock = clock.clone();
        let status = status.clone();
        tokio::spawn(async move {
            let mut tick = tokio::time::interval(FEED_POLL_INTERVAL);
            loop {
                tick.tick().await;
                for (i, adapter) in adapters.iter().enumerate() {
                    let now = clock.now_minute();
                    let mut health =
                        status.feeds.lock().unwrap_or_else(|e| e.into_inner())[i].clone();
                    poll_feed(adapter.as_ref(), reports.clone(), now, &mut health).await;
                    status.feeds.lock().unwrap_or_else(|e| e.into_inner())[i] = health;
                }
            }
        });
    }

    // Write published speeds into Valhalla's traffic file.
    if let (Some(mut writer), Some(t)) = (writer, &config.traffic) {
        status
            .traffic
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .enabled = true;
        let speeds = speeds.clone();
        let clock = clock.clone();
        let status = status.clone();
        let interval = Duration::from_secs(t.interval_secs);
        tokio::spawn(async move {
            let mut tick = tokio::time::interval(interval);
            loop {
                tick.tick().await;
                let now = clock.now_minute();
                let published = speeds.published(now);
                let secs = unix_secs();
                let done = tokio::task::spawn_blocking(move || {
                    let n = writer.apply(&published, secs);
                    (writer, n)
                })
                .await;
                let Ok((w, edges_set)) = done else {
                    eprintln!("traffic writer stopped");
                    status
                        .traffic
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .enabled = false;
                    return;
                };
                writer = w;
                let mut t = status.traffic.lock().unwrap_or_else(|e| e.into_inner());
                t.last_write_minute = Some(now);
                t.edges_set = edges_set;
            }
        });
    }

    // Drop expired reports and old speed buckets every minute.
    {
        let reports = reports.clone();
        let speeds = speeds.clone();
        let clock = clock.clone();
        tokio::spawn(async move {
            let mut tick = tokio::time::interval(MAINTENANCE_INTERVAL);
            loop {
                tick.tick().await;
                let now = clock.now_minute();
                let store = reports.clone();
                match tokio::task::spawn_blocking(move || store.purge_expired(now)).await {
                    Ok(Ok(_)) => {}
                    _ => eprintln!("purge of expired reports failed"),
                }
                speeds.prune(now);
            }
        });
    }

    let state = AppState {
        config: Arc::new(config),
        reports,
        speeds,
        limiter: Arc::new(RateLimiter::new()),
        clock,
        segments,
        status,
    };
    let app = hub::build_app(state);
    axum::serve(
        listener,
        app.into_make_service_with_connect_info::<SocketAddr>(),
    )
    .with_graceful_shutdown(shutdown_signal())
    .await?;
    Ok(())
}

#[tokio::main]
async fn main() {
    if let Err(e) = run().await {
        eprintln!("error: {e:#}");
        std::process::exit(1);
    }
}
