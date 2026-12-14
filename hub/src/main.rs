use hub::api::AppState;
use hub::clock::{Clock, SystemClock};
use hub::feeds::{adapters_from_config, poll_feed, FeedHealth};
use hub::ratelimit::RateLimiter;
use hub::reports::store::ReportStore;
use hub::speeds::SpeedAggregator;
use hub::status::{load_build_info, StatusState};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

const DEFAULT_CONFIG: &str = "/etc/private-nav/hub.toml";
const FEED_POLL_INTERVAL: Duration = Duration::from_secs(300);
const MAINTENANCE_INTERVAL: Duration = Duration::from_secs(60);

struct Args {
    config: PathBuf,
    /// Zero every live speed in this traffic file and exit.
    clear_traffic: Option<PathBuf>,
}

const USAGE: &str = "usage: hub [--config <path>] [--clear-traffic <traffic.tar>]";

fn parse_args() -> Result<Args, String> {
    let mut args = std::env::args().skip(1);
    let mut parsed = Args {
        config: PathBuf::from(DEFAULT_CONFIG),
        clear_traffic: None,
    };
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--config" => {
                parsed.config = args
                    .next()
                    .map(PathBuf::from)
                    .ok_or("--config needs a path")?;
            }
            "--clear-traffic" => {
                parsed.clear_traffic = Some(
                    args.next()
                        .map(PathBuf::from)
                        .ok_or("--clear-traffic needs a path")?,
                );
            }
            other => return Err(format!("unknown argument {other:?}; {USAGE}")),
        }
    }
    Ok(parsed)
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

async fn run() -> anyhow::Result<()> {
    let args = parse_args().map_err(anyhow::Error::msg)?;
    if let Some(file) = &args.clear_traffic {
        // For a hub that cannot start (e.g. a broken hub.toml): the router
        // would otherwise keep routing on the last speeds written.
        hub::traffic::file::clear_file(file)?;
        println!("live speeds cleared");
        return Ok(());
    }
    let config = hub::config::load(&args.config)?;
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
    let (segments, writer) = match &config.traffic {
        Some(t) => {
            let loaded = hub::traffic::load(t)?;
            (Some(loaded.index), loaded.writer)
        }
        None => (None, None),
    };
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

    // Write published speeds into Valhalla's traffic file. On shutdown the
    // writer zeroes every speed before the hub exits (see `writer::run`).
    let (stop_writer, writer_stopped) = tokio::sync::oneshot::channel();
    let writer_task = match (writer, &config.traffic) {
        (Some(writer), Some(t)) => Some(tokio::spawn(hub::traffic::writer::run(
            writer,
            PathBuf::from(&t.file),
            speeds.clone(),
            clock.clone(),
            status.clone(),
            Duration::from_secs(t.interval_secs),
            writer_stopped,
        ))),
        _ => None,
    };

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

    // The index the API reads. With [packs], pack segment lists join the bundle's own index: first from the packs
    // folder at once, then from the signed catalog every refresh_hours; each good index replaces it whole.
    let shared = Arc::new(hub::traffic::SharedIndex::new(segments));
    if let Some(p) = &config.packs {
        let own = config.traffic.as_ref().map(|t| PathBuf::from(&t.segments));
        let client = hub::packs::Refresher::http_client(p)?;
        let refresher = hub::packs::Refresher::new(p.clone(), own, client)?;
        tokio::spawn(hub::packs::run(refresher, shared.clone(), status.clone(), clock.clone()));
    }

    let state = AppState {
        config: Arc::new(config),
        reports,
        speeds,
        limiter: Arc::new(RateLimiter::new()),
        clock,
        segments: shared,
        status,
    };
    let app = hub::build_app(state);
    let served = axum::serve(
        listener,
        app.into_make_service_with_connect_info::<SocketAddr>(),
    )
    .with_graceful_shutdown(shutdown_signal())
    .await;
    // Clear live speeds before exiting, whether serving ended cleanly or not.
    let _ = stop_writer.send(());
    if let Some(task) = writer_task {
        let _ = task.await;
    }
    served?;
    Ok(())
}

#[tokio::main]
async fn main() {
    if let Err(e) = run().await {
        eprintln!("error: {e:#}");
        std::process::exit(1);
    }
}
