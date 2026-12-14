pub mod api;
pub mod clock;
pub mod config;
pub mod feeds;
pub mod geo;
pub mod packs;
pub mod ratelimit;
pub mod reports;
pub mod speeds;
pub mod status;
pub mod traffic;

use axum::routing::{get, post};
use axum::Router;

pub fn build_app(state: api::AppState) -> Router {
    Router::new()
        .route("/.well-known/private-nav", get(api::info::info))
        .route(
            "/v1/reports",
            post(api::reports::submit).get(api::reports::list),
        )
        .route("/status", get(api::status::html))
        .route("/status.json", get(api::status::json))
        .route("/v1/reports/{id}/vote", post(api::reports::vote))
        .route(
            "/v1/speeds",
            post(api::speeds::submit).get(api::speeds::list),
        )
        .with_state(state)
}
