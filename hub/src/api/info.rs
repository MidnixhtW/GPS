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
    });
    if let Some(source) = &c.source {
        info["source"] = json!(source);
    }
    Json(info)
}
