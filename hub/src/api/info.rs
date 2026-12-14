use super::AppState;
use crate::reports::model::ReportType;
use crate::reports::rules::ttl_minutes;
use crate::speeds::MIN_REPORTS;
use axum::extract::State;
use axum::Json;
use serde_json::{json, Value};

pub async fn info(State(state): State<AppState>) -> Json<Value> {
    let c = &state.config;
    let mut info = json!({
        "name": c.name,
        "version": env!("CARGO_PKG_VERSION"),
        "coverage": c.coverage,
        "services": {
            "routing": c.services.routing,
            "tiles": c.services.tiles,
            "search": c.services.search,
        },
        "privacy": {
            "access_logs": false,
            "report_ttl_minutes": ttl_minutes(ReportType::Hazard),
            "closure_ttl_minutes": ttl_minutes(ReportType::Closed),
            "speed_min_reports": MIN_REPORTS,
            "accounts": false,
        },
        "features": {
            "camera_alerts": c.camera_alerts,
        },
    });
    if let Some(source) = &c.source {
        info["source"] = json!(source);
    }
    if let Some(segments) = &c.services.segments {
        info["services"]["segments"] = json!(segments);
    }
    if let Some(places) = &c.services.places {
        info["services"]["places"] = json!(places);
    }
    if let Some(b) = &state.status.build {
        info["map_data"] = json!({
            "version": b.version,
            "state": b.state,
            "osm_timestamp": b.osm_timestamp,
            "built_at": b.built_at,
        });
    }
    Json(info)
}
