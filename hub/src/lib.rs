pub mod clock;
pub mod feeds;
pub mod geo;
pub mod ratelimit;
pub mod reports;
pub mod speeds;
pub mod api;
pub mod config;

use axum::routing::get;
use axum::Router;

pub fn build_app(state: api::AppState) -> Router {
    Router::new()
        .route("/.well-known/private-nav", get(api::info::info))
        .with_state(state)
}
