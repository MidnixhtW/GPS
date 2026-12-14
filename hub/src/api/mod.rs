pub mod info;

use crate::clock::Clock;
use crate::config::Config;
use crate::ratelimit::RateLimiter;
use crate::reports::store::ReportStore;
use crate::speeds::SpeedAggregator;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::json;
use std::sync::Arc;

#[derive(Clone)]
pub struct AppState {
    pub config: Arc<Config>,
    pub reports: Arc<ReportStore>,
    pub speeds: Arc<SpeedAggregator>,
    pub limiter: Arc<RateLimiter>,
    pub clock: Arc<dyn Clock>,
}

#[derive(Debug)]
pub enum ApiError {
    BadRequest(&'static str),
    NotFound,
    TooManyRequests,
    Internal,
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let (status, message) = match self {
            ApiError::BadRequest(m) => (StatusCode::BAD_REQUEST, m),
            ApiError::NotFound => (StatusCode::NOT_FOUND, "not found"),
            ApiError::TooManyRequests => (StatusCode::TOO_MANY_REQUESTS, "too many requests"),
            ApiError::Internal => (StatusCode::INTERNAL_SERVER_ERROR, "internal error"),
        };
        (status, Json(json!({ "error": message }))).into_response()
    }
}
