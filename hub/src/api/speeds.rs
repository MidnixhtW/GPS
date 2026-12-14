use super::{client_ip, ApiError, AppState};
use crate::ratelimit::Action;
use crate::speeds::SegmentId;
use axum::extract::rejection::JsonRejection;
use axum::extract::{ConnectInfo, State};
use axum::http::{HeaderMap, StatusCode};
use axum::Json;
use serde::Deserialize;
use std::net::SocketAddr;

#[derive(Deserialize)]
pub struct SpeedItem {
    way_id: u64,
    index: u32,
    speed_kmh: f64,
}

pub async fn submit(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    body: Result<Json<SpeedItem>, JsonRejection>,
) -> Result<StatusCode, ApiError> {
    let Json(item) = body.map_err(|_| ApiError::BadRequest("invalid request body"))?;
    let now = state.clock.now_minute();
    if !state
        .limiter
        .allow(client_ip(&state.config, peer, &headers), Action::Speed, now)
    {
        return Err(ApiError::TooManyRequests);
    }
    let seg = SegmentId {
        way_id: item.way_id,
        index: item.index,
    };
    // In-memory only and cheap: no need for spawn_blocking.
    state
        .speeds
        .add(seg, item.speed_kmh, now)
        .map_err(|_| ApiError::BadRequest("speed rejected"))?;
    Ok(StatusCode::NO_CONTENT)
}
