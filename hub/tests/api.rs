use axum::body::Body;
use axum::http::Request;
use axum::response::Response;
use axum::Router;
use hub::api::AppState;
use hub::clock::FixedClock;
use hub::config::{self, Config, Services};
use hub::ratelimit::RateLimiter;
use hub::reports::store::ReportStore;
use hub::speeds::SpeedAggregator;
use std::path::Path;
use std::sync::Arc;
use tower::ServiceExt;

fn sample_config() -> Config {
    Config {
        name: "Test Hub".into(),
        listen: "127.0.0.1:0".into(),
        database: ":memory:".into(),
        coverage: serde_json::json!({
            "type": "Polygon",
            "coordinates": [[[-74.02, 40.70], [-73.97, 40.70], [-73.97, 40.74], [-74.02, 40.74], [-74.02, 40.70]]]
        }),
        services: Services {
            routing: "https://routing.test".into(),
            tiles: "https://tiles.test".into(),
            search: "https://search.test".into(),
        },
        feeds: vec![],
        trust_proxy: false,
    }
}

pub fn test_app() -> (Router, Arc<FixedClock>) {
    let clock = Arc::new(FixedClock::new(1_000_000));
    let state = AppState {
        config: Arc::new(sample_config()),
        reports: Arc::new(ReportStore::open(":memory:").unwrap()),
        speeds: Arc::new(SpeedAggregator::default()),
        limiter: Arc::new(RateLimiter::new()),
        clock: clock.clone(),
    };
    (hub::build_app(state), clock)
}

pub async fn body_json(res: Response) -> serde_json::Value {
    let bytes = axum::body::to_bytes(res.into_body(), 1 << 20).await.unwrap();
    serde_json::from_slice(&bytes).unwrap()
}

fn info_request() -> Request<Body> {
    Request::get("/.well-known/private-nav").body(Body::empty()).unwrap()
}

#[tokio::test]
async fn info_describes_server() {
    let (app, _) = test_app();
    let res = app.oneshot(info_request()).await.unwrap();
    assert_eq!(res.status(), 200);
    let v = body_json(res).await;
    assert_eq!(v["privacy"]["access_logs"], false);
    assert_eq!(v["privacy"]["accounts"], false);
    assert_eq!(v["privacy"]["report_ttl_minutes"], 120);
    assert_eq!(v["privacy"]["closure_ttl_minutes"], 240);
    assert_eq!(v["privacy"]["speed_min_reports"], 3);
    assert_eq!(v["version"], env!("CARGO_PKG_VERSION"));
    assert_eq!(v["coverage"]["type"], "Polygon");
    assert!(v["services"]["routing"].is_string());
}

#[tokio::test]
async fn responses_set_no_cookies() {
    let (app, _) = test_app();
    let res = app.oneshot(info_request()).await.unwrap();
    assert!(res.headers().get("set-cookie").is_none());
}

#[test]
fn example_config_loads() {
    let c = config::load(Path::new("hub.example.toml")).unwrap();
    assert!(c.feeds.is_empty());
    assert!(!c.trust_proxy);
}

#[test]
fn point_coverage_rejected() {
    let path = std::env::temp_dir().join(format!("hub-point-{}.toml", std::process::id()));
    std::fs::write(
        &path,
        r#"
name = "x"
listen = "0.0.0.0:8080"
database = "hub.db"
[coverage]
type = "Point"
coordinates = [0.0, 0.0]
[services]
routing = "a"
tiles = "b"
search = "c"
"#,
    )
    .unwrap();
    let r = config::load(&path);
    let _ = std::fs::remove_file(&path);
    assert!(r.is_err());
}
