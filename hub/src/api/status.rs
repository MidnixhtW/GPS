use super::{ApiError, AppState};
use crate::status::{Counts, StatusReport};
use axum::extract::State;
use axum::response::Html;
use axum::Json;

async fn gather(state: &AppState) -> Result<StatusReport, ApiError> {
    let now = state.clock.now_minute();
    let store = state.reports.clone();
    let (user_reports, official_incidents) = tokio::task::spawn_blocking(move || store.counts(now))
        .await
        .map_err(|_| ApiError::Internal)?
        .map_err(|_| ApiError::Internal)?;
    let s = &state.status;
    Ok(StatusReport {
        name: state.config.name.clone(),
        version: env!("CARGO_PKG_VERSION").to_string(),
        started_minute: s.started_minute,
        map_data: s.build.clone(),
        traffic: s.traffic.lock().unwrap_or_else(|e| e.into_inner()).clone(),
        segment_lists: s.segment_lists.lock().unwrap_or_else(|e| e.into_inner()).clone(),
        counts: Counts {
            user_reports,
            official_incidents,
            speed_segments: state.speeds.published(now).len(),
        },
        feeds: s.feeds.lock().unwrap_or_else(|e| e.into_inner()).clone(),
    })
}

pub async fn json(State(state): State<AppState>) -> Result<Json<StatusReport>, ApiError> {
    Ok(Json(gather(&state).await?))
}

pub async fn html(State(state): State<AppState>) -> Result<Html<String>, ApiError> {
    Ok(Html(gather(&state).await?.to_html()))
}
