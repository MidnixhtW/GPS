use hub::api::AppState;
use hub::clock::{Clock, SystemClock};
use hub::feeds::{adapters_from_config, poll_feed};
use hub::ratelimit::RateLimiter;
use hub::reports::store::ReportStore;
use hub::speeds::SpeedAggregator;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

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
    let listener = tokio::net::TcpListener::bind(&config.listen).await?;

    println!("{} listening on {}", config.name, listener.local_addr()?);

    // Poll official feeds, one after another, every 5 minutes (and once at startup).
    // A feed with no successful fetch for a day has its rows dropped; the clock
    // for that starts at startup, so rows kept from a previous run get a day too.
    {
        let reports = reports.clone();
        let clock = clock.clone();
        tokio::spawn(async move {
            let started = clock.now_minute();
            let mut last_success = vec![started; adapters.len()];
            let mut tick = tokio::time::interval(FEED_POLL_INTERVAL);
            loop {
                tick.tick().await;
                for (adapter, last) in adapters.iter().zip(last_success.iter_mut()) {
                    let now = clock.now_minute();
                    poll_feed(adapter.as_ref(), reports.clone(), now, last).await;
                }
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
        segments: None, // wired to [traffic] in the status/writer task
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
