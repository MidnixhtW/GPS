pub mod info;
pub mod reports;
pub mod speeds;
pub mod status;

use crate::clock::Clock;
use crate::config::Config;
use crate::ratelimit::RateLimiter;
use crate::reports::store::ReportStore;
use crate::speeds::SpeedAggregator;
use crate::status::StatusState;
use crate::traffic::SharedIndex;
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::json;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;

#[derive(Clone)]
pub struct AppState {
    pub config: Arc<Config>,
    pub reports: Arc<ReportStore>,
    pub speeds: Arc<SpeedAggregator>,
    pub limiter: Arc<RateLimiter>,
    pub clock: Arc<dyn Clock>,
    /// Segment index (the bundle's own and/or pack segment lists); enables speed items, road-class limits and traffic
    /// by tile. Without one, every speed item is refused.
    pub segments: Arc<SharedIndex>,
    pub status: Arc<StatusState>,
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

/// Map the address used for rate limiting so one client cannot dodge limits by
/// rotating addresses it controls: IPv4-mapped IPv6 becomes the IPv4 address,
/// other IPv6 addresses collapse to their /64 prefix.
pub fn normalize_ip(ip: IpAddr) -> IpAddr {
    match ip {
        IpAddr::V4(_) => ip,
        IpAddr::V6(v6) => match v6.to_ipv4_mapped() {
            Some(v4) => IpAddr::V4(v4),
            None => {
                let masked = u128::from(v6) & !0u128 << 64;
                IpAddr::V6(masked.into())
            }
        },
    }
}

/// The client address for rate limiting. Behind a trusted proxy this is the
/// last `X-Forwarded-For` entry (the one the proxy itself appended), falling
/// back to the socket address when absent or unparseable.
pub fn client_ip(config: &Config, peer: SocketAddr, headers: &HeaderMap) -> IpAddr {
    let forwarded = config
        .trust_proxy
        .then(|| {
            headers
                .get_all("x-forwarded-for")
                .iter()
                .next_back()
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.rsplit(',').next())
                .and_then(|v| v.trim().parse::<IpAddr>().ok())
        })
        .flatten();
    normalize_ip(forwarded.unwrap_or_else(|| peer.ip()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_ips() {
        let ip = |s: &str| s.parse::<IpAddr>().unwrap();
        assert_eq!(normalize_ip(ip("203.0.113.5")), ip("203.0.113.5"));
        assert_eq!(normalize_ip(ip("::ffff:203.0.113.5")), ip("203.0.113.5"));
        assert_eq!(
            normalize_ip(ip("2001:db8:1:2:aaaa:bbbb:cccc:dddd")),
            ip("2001:db8:1:2::")
        );
        assert_eq!(
            normalize_ip(ip("2001:db8:1:2::9")),
            normalize_ip(ip("2001:db8:1:2:f::1"))
        );
    }
}
