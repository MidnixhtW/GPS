use super::{client_ip, ApiError, AppState};
use crate::geo::parse_tile12;
use crate::ratelimit::Action;
use crate::speeds::{SegRef, SegmentId, SegmentKey};
use axum::extract::rejection::{JsonRejection, QueryRejection};
use axum::extract::{ConnectInfo, Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::Json;
use serde::{Deserialize, Serialize};
use std::net::SocketAddr;

/// `(way_id, index)` of a published row with no bundle numbers: way 0 never exists in OSM.
pub const LEGACY_SENTINEL: (u64, u32) = (0, 0);

#[derive(Deserialize)]
pub struct TileQuery {
    tile: Option<String>,
}

/// One published speed (spec §7.1): the key, plus `way_id`/`index` when the segment is from the bundle's own build
/// (for old apps). A row of an old build without keys has only `way_id`/`index`. A pack-only segment (no bundle
/// numbers) carries the sentinel `way_id` 0 / `index` 0: v1.1 apps require both fields to decode the list, and no
/// OSM way has id 0, so they match nothing; v2 apps match by key and skip the sentinel (final review I2).
#[derive(Serialize, PartialEq, Debug)]
pub struct TileSpeed {
    #[serde(skip_serializing_if = "Option::is_none")]
    segment: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    way_id: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    index: Option<u32>,
    speed_kmh: i64,
}

/// One speed report: a v2 app names the segment by key; an old app by the bundle build's `(way_id, index)`, which
/// is accepted only where the bundle's own index is loaded.
#[derive(Deserialize)]
#[serde(untagged)]
pub enum SpeedItem {
    Key { segment: String, speed_kmh: f64 },
    Legacy { way_id: u64, index: u32, speed_kmh: f64 },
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
    let index = state.segments.current();
    let (found, speed_kmh) = match &item {
        SpeedItem::Key { segment, speed_kmh } => {
            let key = SegmentKey::parse(segment).ok_or(ApiError::BadRequest("bad segment"))?;
            (index.as_deref().and_then(|ix| ix.by_key(key).map(|(r, i)| (r, i.class))), *speed_kmh)
        }
        SpeedItem::Legacy { way_id, index: idx, speed_kmh } => {
            let id = SegmentId { way_id: *way_id, index: *idx };
            (index.as_deref().and_then(|ix| ix.by_legacy(id).map(|(r, i)| (r, i.class))), *speed_kmh)
        }
    };
    // No index, or not in it: the hub could never publish it (spec §7.1, §10).
    let (seg, class) = found.ok_or(ApiError::BadRequest("unknown segment"))?;
    // In-memory only and cheap: no need for spawn_blocking.
    state
        .speeds
        .add_capped(seg, speed_kmh, class.max_kmh(), now)
        .map_err(|_| ApiError::BadRequest("speed rejected"))?;
    Ok(StatusCode::NO_CONTENT)
}

/// Published speeds for segments whose midpoint is in a zoom-12 tile, for
/// traffic colors. Not rate limited, like `GET /v1/reports`.
pub async fn list(
    State(state): State<AppState>,
    query: Result<Query<TileQuery>, QueryRejection>,
) -> Result<Json<Vec<TileSpeed>>, ApiError> {
    let Query(q) = query.map_err(|_| ApiError::BadRequest("invalid query"))?;
    let tile = q
        .tile
        .as_deref()
        .and_then(parse_tile12)
        .ok_or(ApiError::BadRequest("tile must be 12/x/y"))?;
    let Some(index) = state.segments.current() else {
        return Ok(Json(Vec::new()));
    };
    let segs = index.in_tile(tile.x, tile.y);
    let in_tile = |s: &SegRef| {
        index
            .get(*s)
            .is_some_and(|i| (i.tile_x, i.tile_y) == (tile.x, tile.y))
    };
    let now = state.clock.now_minute();
    let mut out: Vec<TileSpeed> = state
        .speeds
        .published_among(segs, in_tile, now)
        .into_iter()
        .map(|(s, v)| {
            let legacy = index.get(s).and_then(|i| i.legacy);
            let segment = match s {
                SegRef::Key(k) => Some(k.hex()),
                SegRef::Legacy(_) => None,
            };
            // Every row has `way_id`/`index` (v1.1 apps need both): a key-only row gets the sentinel 0 / 0.
            let (way_id, idx) = match legacy {
                Some(l) => (l.way_id, l.index),
                None => (LEGACY_SENTINEL.0, LEGACY_SENTINEL.1),
            };
            TileSpeed {
                segment,
                way_id: Some(way_id),
                index: Some(idx),
                speed_kmh: v.round() as i64,
            }
        })
        .collect();
    out.sort_by(|a, b| (&a.segment, a.way_id, a.index).cmp(&(&b.segment, b.way_id, b.index)));
    Ok(Json(out))
}
