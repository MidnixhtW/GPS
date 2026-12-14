use axum::body::Body;
use axum::extract::connect_info::MockConnectInfo;
use axum::http::Request;
use axum::response::Response;
use axum::Router;
use hub::api::AppState;
use hub::clock::FixedClock;
use hub::config::{self, Config, Services, TrafficConfig};
use hub::ratelimit::RateLimiter;
use hub::reports::store::ReportStore;
use hub::speeds::SpeedAggregator;
use hub::status::{BuildInfo, StatusState};
use hub::traffic::file::testing::synthetic_tar_bytes;
use hub::traffic::SegmentIndex;
use std::net::SocketAddr;
use std::path::Path;
use std::sync::Arc;
use tower::ServiceExt;
use uuid::Uuid;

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
            routing: Some("https://routing.test".into()),
            tiles: Some("https://tiles.test".into()),
            search: Some("https://search.test".into()),
            segments: None,
            places: None,
            packs: None,
        },
        feeds: vec![],
        trust_proxy: false,
        camera_alerts: false,
        packs: None,
        source: None,
        traffic: None,
        map: None,
    }
}

pub fn test_app() -> (Router, Arc<FixedClock>) {
    test_app_with(sample_config())
}

pub fn test_app_with(config: Config) -> (Router, Arc<FixedClock>) {
    test_app_full(config, None, None)
}

/// Segment index used by the speed tests: all three segments in tile 12/1087/1639.
const CSV: &str = "# version=sample-202612140600\nway_id,index,edge_id,road_class,tile_x,tile_y\n100,0,33576216,primary,1087,1639\n100,1,100685080,primary,1087,1639\n102,0,369120536,motorway,1087,1639\n";

pub fn test_app_with_index(csv: &str) -> (Router, Arc<FixedClock>) {
    let index = SegmentIndex::parse(csv).unwrap();
    test_app_full(sample_config(), Some(Arc::new(index)), None)
}

fn test_app_full(
    config: Config,
    segments: Option<Arc<SegmentIndex>>,
    build: Option<BuildInfo>,
) -> (Router, Arc<FixedClock>) {
    let clock = Arc::new(FixedClock::new(1_000_000));
    let status = Arc::new(StatusState::new(build, 1_000_000, Vec::new()));
    let state = AppState {
        config: Arc::new(config),
        reports: Arc::new(ReportStore::open(":memory:").unwrap()),
        speeds: Arc::new(SpeedAggregator::default()),
        limiter: Arc::new(RateLimiter::new()),
        clock: clock.clone(),
        segments: Arc::new(hub::traffic::SharedIndex::new(segments)),
        status,
    };
    let peer: SocketAddr = "203.0.113.7:4000".parse().unwrap();
    (hub::build_app(state).layer(MockConnectInfo(peer)), clock)
}

pub async fn body_json(res: Response) -> serde_json::Value {
    let bytes = axum::body::to_bytes(res.into_body(), 1 << 20)
        .await
        .unwrap();
    serde_json::from_slice(&bytes).unwrap()
}

fn info_request() -> Request<Body> {
    Request::get("/.well-known/private-nav")
        .body(Body::empty())
        .unwrap()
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
async fn info_hub_only_omits_services() {
    let mut config = sample_config();
    config.services = Services { packs: Some("https://hub.test/packs/catalog.json".into()), ..Services::default() };
    let (app, _) = test_app_with(config);
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    let services = v["services"].as_object().unwrap();
    for absent in ["routing", "tiles", "search", "segments", "places"] {
        assert!(!services.contains_key(absent), "{absent} in {v}");
    }
    assert_eq!(services["packs"], "https://hub.test/packs/catalog.json");
    assert_eq!(v["features"]["speeds"], true);
    assert_eq!(v["features"]["reports"], true);
    // A full server says the same about its hub, and has no packs entry unless set.
    let (app, _) = test_app();
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert_eq!((v["features"]["speeds"].clone(), v["features"]["reports"].clone()), (true.into(), true.into()));
    assert!(v["services"].get("packs").is_none());
}

#[tokio::test]
async fn responses_set_no_cookies() {
    let (app, _) = test_app();
    let res = app.clone().oneshot(info_request()).await.unwrap();
    assert!(res.headers().get("set-cookie").is_none());
    let res = send(
        &app,
        "POST",
        "/v1/reports",
        r#"{"type":"crash","lat":40.7,"lon":-74.0}"#,
    )
    .await;
    assert_eq!(res.status(), 201);
    assert!(res.headers().get("set-cookie").is_none());
    let res = send(&app, "POST", "/v1/reports", r#"{"type":"nope"}"#).await;
    assert_eq!(res.status(), 400);
    assert!(res.headers().get("set-cookie").is_none());
}

#[test]
fn example_config_loads() {
    let c = config::load(Path::new("hub.example.toml")).unwrap();
    assert!(c.feeds.is_empty());
    assert!(!c.trust_proxy);
    assert_eq!(
        c.source.as_deref(),
        Some("https://github.com/MidnixhtW/GPS")
    );
}

#[tokio::test]
async fn info_says_camera_alerts_off_by_default_and_no_places() {
    let (app, _) = test_app();
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert_eq!(v["features"]["camera_alerts"], false);
    assert!(v["services"].get("places").is_none());
}

#[tokio::test]
async fn info_publishes_places_and_camera_flag() {
    let mut config = sample_config();
    config.camera_alerts = true;
    config.services.places = Some("https://nav.test/places/sample-1".into());
    let (app, _) = test_app_with(config);
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert_eq!(v["features"]["camera_alerts"], true);
    assert_eq!(v["services"]["places"], "https://nav.test/places/sample-1");
}

#[test]
fn camera_alerts_and_places_load_from_toml() {
    let path = std::env::temp_dir().join(format!("hub-places-{}.toml", std::process::id()));
    std::fs::write(
        &path,
        r#"
name = "x"
listen = "0.0.0.0:8080"
database = "hub.db"
camera_alerts = true

[coverage]
type = "Polygon"
coordinates = [[[0.0, 0.0], [1.0, 0.0], [1.0, 1.0], [0.0, 0.0]]]

[services]
routing = "https://r"
tiles = "https://t"
search = "https://s"
places = "https://p/places/v1"
"#,
    )
    .unwrap();
    let config = hub::config::load(&path).unwrap();
    std::fs::remove_file(&path).ok();
    assert!(config.camera_alerts);
    assert_eq!(config.services.places.as_deref(), Some("https://p/places/v1"));
}

#[tokio::test]
async fn info_includes_source_only_when_set() {
    let (app, _) = test_app();
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert!(v.get("source").is_none());

    let mut config = sample_config();
    config.source = Some("https://example.org/hub-src".into());
    let (app, _) = test_app_with(config);
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert_eq!(v["source"], "https://example.org/hub-src");
}

#[test]
fn duplicate_feed_names_rejected() {
    let path = std::env::temp_dir().join(format!("hub-dupfeed-{}.toml", std::process::id()));
    std::fs::write(
        &path,
        r#"
name = "x"
listen = "0.0.0.0:8080"
database = "hub.db"
[coverage]
type = "Polygon"
coordinates = [[[0.0, 0.0], [1.0, 0.0], [1.0, 1.0], [0.0, 0.0]]]
[services]
routing = "a"
tiles = "b"
search = "c"
[[feeds]]
kind = "wzdx"
name = "dot"
url = "https://a.invalid/feed"
[[feeds]]
kind = "wzdx"
name = "dot"
url = "https://b.invalid/feed"
"#,
    )
    .unwrap();
    let r = config::load(&path);
    let _ = std::fs::remove_file(&path);
    let err = r.expect_err("duplicate feed names must be rejected");
    assert!(format!("{err:#}").contains("duplicate feed name"));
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

async fn send(app: &Router, method: &str, uri: &str, body: &str) -> Response {
    send_with(app, method, uri, body, &[]).await
}

async fn send_with(
    app: &Router,
    method: &str,
    uri: &str,
    body: &str,
    headers: &[(&str, &str)],
) -> Response {
    let mut req = Request::builder()
        .method(method)
        .uri(uri)
        .header("content-type", "application/json");
    for (k, v) in headers {
        req = req.header(*k, *v);
    }
    app.clone()
        .oneshot(req.body(Body::from(body.to_string())).unwrap())
        .await
        .unwrap()
}

async fn post(app: &Router, uri: &str, body: &str) -> Response {
    send(app, "POST", uri, body).await
}

async fn get(app: &Router, uri: &str) -> Response {
    send(app, "GET", uri, "").await
}

fn report_body(kind: &str, lat: f64, lon: f64) -> String {
    format!(r#"{{"type":"{kind}","lat":{lat},"lon":{lon}}}"#)
}

#[tokio::test]
async fn report_then_corroborate_then_list() {
    let (app, clock) = test_app();
    clock.set(100);
    let res = post(
        &app,
        "/v1/reports",
        &report_body("crash", 40.7128, -74.0060),
    )
    .await;
    assert_eq!(res.status(), 201);
    let id1 = body_json(res).await["id"].as_str().unwrap().to_string();
    // Uncorroborated: not yet visible.
    let res = get(&app, "/v1/reports?tile=12/1205/1540").await;
    assert_eq!(body_json(res).await.as_array().unwrap().len(), 0);

    clock.set(103);
    // ~22 m north.
    let res = post(
        &app,
        "/v1/reports",
        &report_body("crash", 40.7130, -74.0060),
    )
    .await;
    assert_eq!(res.status(), 201);
    let id2 = body_json(res).await["id"].as_str().unwrap().to_string();
    assert_eq!(id1, id2);

    let res = get(&app, "/v1/reports?tile=12/1205/1540").await;
    assert_eq!(res.status(), 200);
    let v = body_json(res).await;
    let items = v.as_array().unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0]["id"], id1.as_str());
    assert_eq!(items[0]["type"], "crash");
    assert_eq!(items[0]["source"], "user");
    assert_eq!(items[0]["created_minute"], 100);
    assert_eq!(items[0]["last_confirmed_minute"], 103);
    assert!(items[0]["lat"].is_f64() && items[0]["lon"].is_f64());
}

#[tokio::test]
async fn bad_coordinates_rejected() {
    let (app, _) = test_app();
    for body in [
        r#"{"type":"crash","lat":91,"lon":0}"#,
        r#"{"type":"crash","lat":86,"lon":0}"#,
        r#"{"type":"crash","lat":0,"lon":-181}"#,
        r#"{"type":"crash","lat":"NaN","lon":0}"#,
        r#"{"type":"crash","lat":1e999,"lon":0}"#,
        r#"{"type":"crash","lat":0}"#,
        "not json",
    ] {
        let res = post(&app, "/v1/reports", body).await;
        assert_eq!(res.status(), 400, "{body}");
        assert!(body_json(res).await["error"].is_string());
    }
    // lat 86 is past the Web Mercator limit; were it stored it would clamp into
    // tile row 0. Send it twice (which would corroborate) and check nothing shows.
    for _ in 0..2 {
        let res = post(&app, "/v1/reports", r#"{"type":"crash","lat":86,"lon":0}"#).await;
        assert_eq!(res.status(), 400);
    }
    let res = get(&app, "/v1/reports?tile=12/2048/0").await;
    assert_eq!(res.status(), 200);
    assert!(body_json(res).await.as_array().unwrap().is_empty());
}

#[tokio::test]
async fn unknown_type_rejected() {
    let (app, _) = test_app();
    assert_eq!(
        post(&app, "/v1/reports", r#"{"type":"tornado","lat":1,"lon":1}"#)
            .await
            .status(),
        400
    );
}

#[tokio::test]
async fn bad_tiles_rejected() {
    let (app, _) = test_app();
    for q in ["13/1/1", "12/4096/1", "12/1/4096", "abc", ""] {
        assert_eq!(
            get(&app, &format!("/v1/reports?tile={q}")).await.status(),
            400,
            "{q}"
        );
    }
    assert_eq!(get(&app, "/v1/reports").await.status(), 400);
}

#[tokio::test]
async fn vote_on_unknown_is_404() {
    let (app, _) = test_app();
    let uri = format!("/v1/reports/{}/vote", Uuid::new_v4());
    assert_eq!(
        post(&app, &uri, r#"{"still_there":true}"#).await.status(),
        404
    );
}

#[tokio::test]
async fn vote_with_bad_uuid_or_body_is_400() {
    let (app, _) = test_app();
    assert_eq!(
        post(
            &app,
            "/v1/reports/not-a-uuid/vote",
            r#"{"still_there":true}"#
        )
        .await
        .status(),
        400
    );
    let uri = format!("/v1/reports/{}/vote", Uuid::new_v4());
    assert_eq!(
        post(&app, &uri, r#"{"still_there":"yes"}"#).await.status(),
        400
    );
}

#[tokio::test]
async fn vote_on_live_report_is_204_and_gone_votes_remove_it() {
    let (app, clock) = test_app();
    clock.set(10);
    let body = report_body("hazard", 40.71, -74.0);
    post(&app, "/v1/reports", &body).await;
    let id = body_json(post(&app, "/v1/reports", &body).await).await["id"]
        .as_str()
        .unwrap()
        .to_string();
    let uri = format!("/v1/reports/{id}/vote");
    // The second submit counted as a confirmation (still_votes = 1), so removal
    // needs gone_votes >= 3.
    for _ in 0..3 {
        assert_eq!(
            post(&app, &uri, r#"{"still_there":false}"#).await.status(),
            204
        );
    }
    assert_eq!(
        post(&app, &uri, r#"{"still_there":true}"#).await.status(),
        404
    );
}

#[tokio::test]
async fn vote_on_expired_is_404() {
    let (app, clock) = test_app();
    clock.set(0);
    let body = report_body("crash", 40.7128, -74.0060);
    post(&app, "/v1/reports", &body).await;
    let id = body_json(post(&app, "/v1/reports", &body).await).await["id"]
        .as_str()
        .unwrap()
        .to_string();
    clock.set(500);
    let uri = format!("/v1/reports/{id}/vote");
    assert_eq!(
        post(&app, &uri, r#"{"still_there":true}"#).await.status(),
        404
    );
}

async fn eleven_reports(app: &Router, headers: &[&[(&str, &str)]]) -> Vec<u16> {
    let mut out = vec![];
    for (i, h) in headers.iter().enumerate() {
        let body = report_body("crash", 10.0 + i as f64, 20.0);
        out.push(
            send_with(app, "POST", "/v1/reports", &body, h)
                .await
                .status()
                .as_u16(),
        );
    }
    out
}

#[tokio::test]
async fn eleventh_report_is_429() {
    let (app, _) = test_app();
    let none: &[(&str, &str)] = &[];
    let codes = eleven_reports(&app, &[none; 11]).await;
    assert!(codes[..10].iter().all(|c| *c == 201), "{codes:?}");
    assert_eq!(codes[10], 429);
}

#[tokio::test]
async fn forwarded_for_ignored_unless_trusted() {
    let (app, _) = test_app();
    let hs: Vec<[(&str, &str); 1]> = (0..11)
        .map(|i| {
            [(
                "x-forwarded-for",
                if i % 2 == 0 {
                    "198.51.100.1"
                } else {
                    "198.51.100.2"
                },
            )]
        })
        .collect();
    let refs: Vec<&[(&str, &str)]> = hs.iter().map(|h| &h[..]).collect();
    assert_eq!(*eleven_reports(&app, &refs).await.last().unwrap(), 429);
}

#[tokio::test]
async fn forwarded_for_last_entry_used_when_trusted() {
    let mut cfg = sample_config();
    cfg.trust_proxy = true;
    let (app, _) = test_app_with(cfg);
    // Client-supplied first entries vary; the proxy-appended last entry is constant.
    let hs: Vec<[(&str, String); 1]> = (0..11)
        .map(|i| [("x-forwarded-for", format!("10.0.0.{i}, 198.51.100.9"))])
        .collect();
    let hs: Vec<Vec<(&str, &str)>> = hs.iter().map(|h| vec![(h[0].0, h[0].1.as_str())]).collect();
    let refs: Vec<&[(&str, &str)]> = hs.iter().map(|h| &h[..]).collect();
    assert_eq!(*eleven_reports(&app, &refs).await.last().unwrap(), 429);
    // A different last entry is a different client; garbage falls back to the socket address.
    let res = send_with(
        &app,
        "POST",
        "/v1/reports",
        &report_body("crash", 50.0, 20.0),
        &[("x-forwarded-for", "198.51.100.10")],
    )
    .await;
    assert_eq!(res.status(), 201);
    let res = send_with(
        &app,
        "POST",
        "/v1/reports",
        &report_body("crash", 51.0, 20.0),
        &[("x-forwarded-for", "garbage")],
    )
    .await;
    assert_eq!(res.status(), 201);
}

#[tokio::test]
async fn speeds_accept_single_item_only() {
    let (app, _) = test_app_with_index(CSV);
    assert_eq!(
        post(
            &app,
            "/v1/speeds",
            r#"{"way_id":100,"index":0,"speed_kmh":42}"#
        )
        .await
        .status(),
        204
    );
    for body in [
        r#"[{"way_id":100,"index":0,"speed_kmh":42}]"#,
        r#"{"way_id":100,"index":0,"speed_kmh":250}"#,
        r#"{"way_id":100,"index":0,"speed_kmh":-1}"#,
        r#"{"speed_kmh":42}"#,
    ] {
        assert_eq!(post(&app, "/v1/speeds", body).await.status(), 400, "{body}");
    }
}

fn speed(way_id: u64, index: u32, kmh: f64) -> String {
    format!(r#"{{"way_id":{way_id},"index":{index},"speed_kmh":{kmh}}}"#)
}

#[tokio::test]
async fn residential_limit_applies() {
    let csv = "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n7,0,33576216,residential,1,1\n";
    let (app, _) = test_app_with_index(csv);
    assert_eq!(
        send(&app, "POST", "/v1/speeds", &speed(7, 0, 85.0))
            .await
            .status(),
        400
    );
    assert_eq!(
        send(&app, "POST", "/v1/speeds", &speed(7, 0, 79.0))
            .await
            .status(),
        204
    );
}

#[tokio::test]
async fn unknown_segment_rejected_with_index() {
    let (app, _) = test_app_with_index(CSV);
    let res = send(&app, "POST", "/v1/speeds", &speed(999, 0, 30.0)).await;
    assert_eq!(res.status(), 400);
    assert_eq!(body_json(res).await["error"], "unknown segment");
    let res = send(&app, "POST", "/v1/speeds", &speed(100, 0, 170.0)).await;
    assert_eq!(body_json(res).await["error"], "speed rejected");
}

/// v2 (Task 38): with no segment index a hub can't check or publish a segment, so it takes no speed item at all.
#[tokio::test]
async fn without_index_every_speed_item_rejected() {
    let (app, _) = test_app();
    for body in [speed(999, 0, 150.0), key_speed("00000000000000a0", 30.0)] {
        let res = send(&app, "POST", "/v1/speeds", &body).await;
        assert_eq!(res.status(), 400, "{body}");
        assert_eq!(body_json(res).await["error"], "unknown segment");
    }
}

// --- Task 38: stable segment keys ------------------------------------------------------------------------------

/// The bundle's own build, with keys (v2 `segment_index.write_csv`).
const OWN_KEYS: &str = "# version=own-1\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n\
    100,0,33576216,primary,1087,1639,00000000000000a0\n\
    7,0,100685080,residential,1087,1639,00000000000000b7\n";
/// Two pack versions' segment lists (the hub's catalog refresh): c1 is in both; their way ids and edges are the
/// packs' own and mean nothing here.
const PACK_V1: &str = "# version=2026-12-02\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n\
    500,0,1,primary,1087,1639,00000000000000c1\n\
    501,0,2,primary,1087,1639,00000000000000a1\n";
const PACK_V2: &str = "# version=2027-01-02\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n\
    500,3,9,primary,1087,1639,00000000000000c1\n\
    502,0,3,motorway,1087,1639,00000000000000b1\n";

fn key_speed(key: &str, kmh: f64) -> String {
    format!(r#"{{"segment":"{key}","speed_kmh":{kmh}}}"#)
}

fn app_with(own: Option<&str>, packs: &[&str]) -> Router {
    let index = SegmentIndex::parse_many(own, packs).unwrap();
    test_app_full(sample_config(), Some(Arc::new(index)), None).0
}

#[tokio::test]
async fn key_item_accepted_and_capped_by_class() {
    let app = app_with(Some(OWN_KEYS), &[]);
    let res = send(&app, "POST", "/v1/speeds", &key_speed("00000000000000b7", 85.0)).await;
    assert_eq!(res.status(), 400);
    assert_eq!(body_json(res).await["error"], "speed rejected");
    assert_eq!(send(&app, "POST", "/v1/speeds", &key_speed("00000000000000b7", 79.0)).await.status(), 204);
}

#[tokio::test]
async fn legacy_item_accepted_with_bundle_index() {
    // An old app (way_id/index) and a v2 app (key) report the same road: their reports count together.
    let app = app_with(Some(OWN_KEYS), &[PACK_V1]);
    assert_eq!(send(&app, "POST", "/v1/speeds", &speed(100, 0, 30.0)).await.status(), 204);
    assert_eq!(send(&app, "POST", "/v1/speeds", &speed(100, 0, 40.0)).await.status(), 204);
    assert_eq!(send(&app, "POST", "/v1/speeds", &key_speed("00000000000000a0", 50.0)).await.status(), 204);
    assert_eq!(
        body_json(get(&app, "/v1/speeds?tile=12/1087/1639").await).await,
        serde_json::json!([{"segment": "00000000000000a0", "way_id": 100, "index": 0, "speed_kmh": 40}])
    );
}

#[tokio::test]
async fn legacy_item_rejected_without_legacy_map() {
    // A hub that has only pack segment lists: (way_id, index) means nothing across builds (spec §6.4).
    let app = app_with(None, &[PACK_V1]);
    let res = send(&app, "POST", "/v1/speeds", &speed(500, 0, 30.0)).await;
    assert_eq!(res.status(), 400);
    assert_eq!(body_json(res).await["error"], "unknown segment");
    assert_eq!(send(&app, "POST", "/v1/speeds", &key_speed("00000000000000c1", 30.0)).await.status(), 204);
}

#[tokio::test]
async fn unknown_key_rejected_400() {
    let app = app_with(Some(OWN_KEYS), &[PACK_V1]);
    let res = send(&app, "POST", "/v1/speeds", &key_speed("ffffffffffffffff", 30.0)).await;
    assert_eq!(res.status(), 400);
    assert_eq!(body_json(res).await["error"], "unknown segment");
}

#[tokio::test]
async fn bad_hex_rejected_400() {
    let app = app_with(Some(OWN_KEYS), &[]);
    for key in ["00000000000000A0", "00000000000000a", "00000000000000a00", "0x000000000000a0", "zzzzzzzzzzzzzzzz", ""] {
        let res = send(&app, "POST", "/v1/speeds", &key_speed(key, 30.0)).await;
        assert_eq!(res.status(), 400, "{key}");
        assert_eq!(body_json(res).await["error"], "bad segment", "{key}");
    }
    for body in [r#"{"segment":7,"speed_kmh":30}"#, r#"{"segment":null,"speed_kmh":30}"#] {
        assert_eq!(post(&app, "/v1/speeds", body).await.status(), 400, "{body}");
    }
}

#[tokio::test]
async fn union_of_two_versions_merges_same_key() {
    // Phones on two pack versions report the road both share: three reports, split across versions, publish.
    let app = app_with(None, &[PACK_V1, PACK_V2]);
    for v in [30.0, 40.0, 50.0] {
        assert_eq!(send(&app, "POST", "/v1/speeds", &key_speed("00000000000000c1", v)).await.status(), 204);
    }
    // Each version's own roads are accepted too.
    assert_eq!(send(&app, "POST", "/v1/speeds", &key_speed("00000000000000a1", 30.0)).await.status(), 204);
    assert_eq!(send(&app, "POST", "/v1/speeds", &key_speed("00000000000000b1", 190.0)).await.status(), 204);
    assert_eq!(
        body_json(get(&app, "/v1/speeds?tile=12/1087/1639").await).await,
        serde_json::json!([{"segment": "00000000000000c1", "way_id": 0, "index": 0, "speed_kmh": 40}])
    );
    let index = SegmentIndex::parse_many(None, &[PACK_V1, PACK_V2]).unwrap();
    assert_eq!(index.len(), 3, "c1 is listed once");
    assert_eq!(index.versions(), ["2026-12-02", "2027-01-02"]);
}

#[tokio::test]
async fn list_returns_segment_and_legacy_fields() {
    let app = app_with(Some(OWN_KEYS), &[PACK_V1]);
    for _ in 0..3 {
        send(&app, "POST", "/v1/speeds", &key_speed("00000000000000c1", 60.0)).await;
        send(&app, "POST", "/v1/speeds", &key_speed("00000000000000a0", 30.0)).await;
    }
    // The bundle's own segment also carries its way_id/index (for old apps); a pack-only one has its key and the
    // sentinel way 0 / index 0, which no OSM way has, so v1.1 apps (which need both fields) decode it and match nothing.
    assert_eq!(
        body_json(get(&app, "/v1/speeds?tile=12/1087/1639").await).await,
        serde_json::json!([
            {"segment": "00000000000000a0", "way_id": 100, "index": 0, "speed_kmh": 30},
            {"segment": "00000000000000c1", "way_id": 0, "index": 0, "speed_kmh": 60}
        ])
    );
}

/// v1.1's `TileSpeed` exactly (android/core `HubModels.kt` at v1.1): `way_id` and `index` are required, with no
/// defaults, and unknown fields are ignored (`ServerJson { ignoreUnknownKeys = true }`).
#[derive(serde::Deserialize, Debug, PartialEq)]
struct V11TileSpeed {
    way_id: i64,
    index: i32,
    speed_kmh: i32,
}

#[tokio::test]
async fn v1_1_apps_decode_a_list_with_pack_only_rows() {
    // Final review I2: a v2 full bundle with pack lists loaded publishes pack-only segments. A v1.1 phone reading the
    // tile must still get every speed (one undecodable row would lose the whole tile).
    let app = app_with(Some(OWN_KEYS), &[PACK_V1]);
    for _ in 0..3 {
        send(&app, "POST", "/v1/speeds", &key_speed("00000000000000c1", 60.0)).await;
        send(&app, "POST", "/v1/speeds", &key_speed("00000000000000a0", 30.0)).await;
    }
    let body = get(&app, "/v1/speeds?tile=12/1087/1639").await;
    let bytes = axum::body::to_bytes(body.into_body(), usize::MAX).await.unwrap();
    let rows: Vec<V11TileSpeed> = serde_json::from_slice(&bytes).expect("v1.1 decodes the list");
    assert_eq!(
        rows,
        vec![
            V11TileSpeed { way_id: 100, index: 0, speed_kmh: 30 },
            V11TileSpeed { way_id: 0, index: 0, speed_kmh: 60 },
        ]
    );
}

#[tokio::test]
async fn traffic_by_tile() {
    let (app, _) = test_app_with_index(CSV);
    for v in [30.0, 40.0, 50.0] {
        assert_eq!(
            send(&app, "POST", "/v1/speeds", &speed(100, 0, v))
                .await
                .status(),
            204
        );
    }
    // two reports only: not published
    for v in [30.0, 40.0] {
        send(&app, "POST", "/v1/speeds", &speed(100, 1, v)).await;
    }
    let res = get(&app, "/v1/speeds?tile=12/1087/1639").await;
    assert_eq!(res.status(), 200);
    assert_eq!(
        body_json(res).await,
        serde_json::json!([{"way_id": 100, "index": 0, "speed_kmh": 40}])
    );
    assert_eq!(
        body_json(get(&app, "/v1/speeds?tile=12/0/0").await).await,
        serde_json::json!([])
    );
    assert_eq!(get(&app, "/v1/speeds?tile=13/1/1").await.status(), 400);
    assert_eq!(get(&app, "/v1/speeds").await.status(), 400);
}

/// Review Focus 1: a traffic file that does not match the index turns off
/// only the writer. The index stays, so speeds are still accepted (204) and
/// the road-class cap still applies.
#[tokio::test]
async fn mismatched_traffic_file_keeps_speeds_and_class_limits() {
    let dir = tempfile::tempdir().unwrap();
    let segments = dir.path().join("segments.csv");
    let file = dir.path().join("traffic.tar");
    std::fs::write(
        &segments,
        "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n7,0,369120536,residential,1,1\n",
    )
    .unwrap();
    // Tile 21784 with 4 edges: the segment's edge (local 11) is not in it.
    std::fs::write(&file, synthetic_tar_bytes(&[(21784, 4)])).unwrap();
    let loaded = hub::traffic::load(&TrafficConfig {
        segments: segments.to_string_lossy().into_owned(),
        file: file.to_string_lossy().into_owned(),
        interval_secs: 120,
    })
    .unwrap();
    assert!(loaded.writer.is_none());
    assert_eq!(loaded.off, Some(hub::traffic::WriterOff::Mismatch));
    let (app, _) = test_app_full(sample_config(), Some(loaded.index), None);
    assert_eq!(
        send(&app, "POST", "/v1/speeds", &speed(7, 0, 79.0))
            .await
            .status(),
        204
    );
    assert_eq!(
        send(&app, "POST", "/v1/speeds", &speed(7, 0, 85.0))
            .await
            .status(),
        400
    );
    let res = send(&app, "POST", "/v1/speeds", &speed(8, 0, 30.0)).await;
    assert_eq!(body_json(res).await["error"], "unknown segment");
}

#[tokio::test]
async fn traffic_by_tile_lists_every_published_segment_sorted() {
    let (app, _) = test_app_with_index(CSV);
    // Published in reverse order of the expected output.
    for (way, idx, v) in [(102, 0, 100.0), (100, 1, 60.0), (100, 0, 30.0)] {
        for _ in 0..3 {
            assert_eq!(
                send(&app, "POST", "/v1/speeds", &speed(way, idx, v))
                    .await
                    .status(),
                204
            );
        }
    }
    assert_eq!(
        body_json(get(&app, "/v1/speeds?tile=12/1087/1639").await).await,
        serde_json::json!([
            {"way_id": 100, "index": 0, "speed_kmh": 30},
            {"way_id": 100, "index": 1, "speed_kmh": 60},
            {"way_id": 102, "index": 0, "speed_kmh": 100}
        ])
    );
    // A segment published in another tile is not listed here.
    let (app, _) = test_app_with_index(
        "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n1,0,1,primary,5,5\n2,0,2,primary,6,6\n",
    );
    for _ in 0..3 {
        send(&app, "POST", "/v1/speeds", &speed(2, 0, 50.0)).await;
    }
    assert_eq!(
        body_json(get(&app, "/v1/speeds?tile=12/5/5").await).await,
        serde_json::json!([])
    );
}

#[tokio::test]
async fn traffic_by_tile_without_index_is_empty() {
    let (app, _) = test_app();
    let res = get(&app, "/v1/speeds?tile=12/1087/1639").await;
    assert_eq!(res.status(), 200);
    assert_eq!(body_json(res).await, serde_json::json!([]));
}

fn sample_build() -> BuildInfo {
    BuildInfo {
        version: "sample-1".into(),
        state: "sample".into(),
        osm_timestamp: Some("2026-12-13T21:00:00Z".into()),
        built_at: "2026-12-14T06:00:00Z".into(),
    }
}

#[tokio::test]
async fn info_has_map_data_when_built() {
    let (app, _) = test_app();
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert!(v.get("map_data").is_none());
    assert!(v["services"].get("segments").is_none());

    let mut config = sample_config();
    config.services.segments = Some("https://nav.test/segments/sample-1".into());
    let (app, _) = test_app_full(config, None, Some(sample_build()));
    let v = body_json(app.oneshot(info_request()).await.unwrap()).await;
    assert_eq!(v["map_data"]["version"], "sample-1");
    assert_eq!(v["map_data"]["state"], "sample");
    assert_eq!(v["map_data"]["osm_timestamp"], "2026-12-13T21:00:00Z");
    assert_eq!(v["map_data"]["built_at"], "2026-12-14T06:00:00Z");
    assert_eq!(
        v["services"]["segments"],
        "https://nav.test/segments/sample-1"
    );
}

#[tokio::test]
async fn status_json_counts_and_no_personal_data() {
    let (app, _) = test_app_with_index(CSV);
    for lat in [40.7128, 40.7129] {
        let res = send(
            &app,
            "POST",
            "/v1/reports",
            &report_body("crash", lat, -74.006),
        )
        .await;
        assert_eq!(res.status(), 201);
    }
    for v in [30.0, 40.0, 50.0] {
        assert_eq!(
            send(&app, "POST", "/v1/speeds", &speed(100, 0, v))
                .await
                .status(),
            204
        );
    }
    let res = get(&app, "/status.json").await;
    assert_eq!(res.status(), 200);
    let bytes = axum::body::to_bytes(res.into_body(), 1 << 20)
        .await
        .unwrap();
    let text = String::from_utf8(bytes.to_vec()).unwrap();
    let v: serde_json::Value = serde_json::from_str(&text).unwrap();
    assert_eq!(v["name"], "Test Hub");
    assert_eq!(v["counts"]["user_reports"], 1);
    assert_eq!(v["counts"]["official_incidents"], 0);
    assert_eq!(v["counts"]["speed_segments"], 1);
    assert_eq!(v["feeds"], serde_json::json!([]));
    assert_eq!(v["traffic"]["enabled"], false);
    assert!(v["map_data"].is_null());
    for needle in ["203.0.113.7", "40.71", "-74.00"] {
        assert!(!text.contains(needle), "{needle} in {text}");
    }
}

#[tokio::test]
async fn status_html() {
    let mut config = sample_config();
    config.name = "Test <Hub>".into();
    let (app, _) = test_app_full(config, None, Some(sample_build()));
    let res = get(&app, "/status").await;
    assert_eq!(res.status(), 200);
    let ct = res.headers()["content-type"].to_str().unwrap().to_string();
    assert!(ct.starts_with("text/html"), "{ct}");
    let bytes = axum::body::to_bytes(res.into_body(), 1 << 20)
        .await
        .unwrap();
    let body = String::from_utf8(bytes.to_vec()).unwrap();
    assert!(body.contains("Test &lt;Hub&gt;"), "name is escaped");
    assert!(body.contains("Map data"));
    assert!(body.contains("sample-1"));
    assert!(!body.contains("<script"));
    assert!(
        !body.contains("http://") && !body.contains("https://"),
        "no external resources"
    );
}
