use super::{client_ip, ApiError, AppState};
use crate::geo::{parse_tile12, valid_lat_lon};
use crate::ratelimit::Action;
use crate::reports::model::{Report, ReportType, Source};
use crate::reports::store::VoteOutcome;
use axum::extract::rejection::{JsonRejection, PathRejection, QueryRejection};
use axum::extract::{ConnectInfo, Path, Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::Json;
use serde::{Deserialize, Serialize};
use std::net::SocketAddr;
use uuid::Uuid;

#[derive(Deserialize)]
pub struct NewReport {
    #[serde(rename = "type")]
    kind: ReportType,
    lat: f64,
    lon: f64,
}

#[derive(Serialize)]
pub struct Created {
    id: Uuid,
}

#[derive(Deserialize)]
pub struct TileQuery {
    tile: Option<String>,
}

#[derive(Deserialize)]
pub struct Vote {
    still_there: bool,
}

#[derive(Serialize)]
pub struct ReportView {
    id: Uuid,
    #[serde(rename = "type")]
    kind: ReportType,
    lat: f64,
    lon: f64,
    source: Source,
    created_minute: i64,
    last_confirmed_minute: i64,
}

impl From<Report> for ReportView {
    fn from(r: Report) -> Self {
        ReportView {
            id: r.id,
            kind: r.kind,
            lat: r.lat,
            lon: r.lon,
            source: r.source,
            created_minute: r.created_minute,
            last_confirmed_minute: r.last_confirmed_minute,
        }
    }
}

pub async fn submit(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    body: Result<Json<NewReport>, JsonRejection>,
) -> Result<(StatusCode, Json<Created>), ApiError> {
    let Json(body) = body.map_err(|_| ApiError::BadRequest("invalid request body"))?;
    if !valid_lat_lon(body.lat, body.lon) {
        return Err(ApiError::BadRequest("invalid coordinates"));
    }
    let now = state.clock.now_minute();
    if !state.limiter.allow(
        client_ip(&state.config, peer, &headers),
        Action::Report,
        now,
    ) {
        return Err(ApiError::TooManyRequests);
    }
    let store = state.reports.clone();
    let id = tokio::task::spawn_blocking(move || store.submit(body.kind, body.lat, body.lon, now))
        .await
        .map_err(|_| ApiError::Internal)?
        .map_err(|_| ApiError::Internal)?;
    Ok((StatusCode::CREATED, Json(Created { id })))
}

pub async fn list(
    State(state): State<AppState>,
    query: Result<Query<TileQuery>, QueryRejection>,
) -> Result<Json<Vec<ReportView>>, ApiError> {
    let Query(q) = query.map_err(|_| ApiError::BadRequest("invalid query"))?;
    let tile = q
        .tile
        .as_deref()
        .and_then(parse_tile12)
        .ok_or(ApiError::BadRequest("tile must be 12/x/y"))?;
    let now = state.clock.now_minute();
    let store = state.reports.clone();
    let reports = tokio::task::spawn_blocking(move || store.in_tile(tile, now))
        .await
        .map_err(|_| ApiError::Internal)?
        .map_err(|_| ApiError::Internal)?;
    Ok(Json(reports.into_iter().map(ReportView::from).collect()))
}

pub async fn vote(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    id: Result<Path<Uuid>, PathRejection>,
    body: Result<Json<Vote>, JsonRejection>,
) -> Result<StatusCode, ApiError> {
    let Path(id) = id.map_err(|_| ApiError::BadRequest("invalid report id"))?;
    let Json(body) = body.map_err(|_| ApiError::BadRequest("invalid request body"))?;
    let now = state.clock.now_minute();
    if !state
        .limiter
        .allow(client_ip(&state.config, peer, &headers), Action::Vote, now)
    {
        return Err(ApiError::TooManyRequests);
    }
    let store = state.reports.clone();
    let outcome = tokio::task::spawn_blocking(move || store.vote(id, body.still_there, now))
        .await
        .map_err(|_| ApiError::Internal)?
        .map_err(|_| ApiError::Internal)?;
    match outcome {
        VoteOutcome::Recorded => Ok(StatusCode::NO_CONTENT),
        VoteOutcome::NotFound => Err(ApiError::NotFound),
    }
}
