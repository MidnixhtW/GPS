//! WZDx v4 feed adapter.

use super::{FeedAdapter, OfficialIncident};
use crate::geo::{round_coord, valid_lat_lon};
use crate::reports::model::ReportType;
use anyhow::{bail, Context};
use async_trait::async_trait;
use serde_json::Value;
use std::time::Duration;

/// Responses larger than this are rejected.
const MAX_BODY_BYTES: usize = 20 * 1024 * 1024;

/// Parse a WZDx v4 FeatureCollection. Features that are unusable are skipped,
/// but if there are features and none is usable the feed is treated as broken
/// (likely schema drift) and an error is returned. An empty collection is Ok.
pub fn parse_wzdx(json: &str) -> anyhow::Result<Vec<OfficialIncident>> {
    let root: Value = serde_json::from_str(json).context("invalid JSON")?;
    if root.get("type").and_then(Value::as_str) != Some("FeatureCollection") {
        bail!("not a FeatureCollection");
    }
    let features = root
        .get("features")
        .and_then(Value::as_array)
        .context("missing features")?;
    let incidents: Vec<_> = features.iter().filter_map(parse_feature).collect();
    if incidents.is_empty() && !features.is_empty() {
        bail!("no usable features");
    }
    Ok(incidents)
}

fn parse_feature(f: &Value) -> Option<OfficialIncident> {
    let props = f.get("properties")?;
    let kind = match props.pointer("/core_details/event_type")?.as_str()? {
        "work-zone" => {
            if props.get("vehicle_impact").and_then(Value::as_str) == Some("all-lanes-closed") {
                ReportType::Closed
            } else {
                ReportType::Construction
            }
        }
        "detour" => ReportType::Closed,
        _ => return None,
    };
    let geom = f.get("geometry")?;
    let coords = geom.get("coordinates")?.as_array()?;
    let pos = match geom.get("type")?.as_str()? {
        "LineString" => coords.get(coords.len() / 2)?,
        "MultiPoint" => coords.first()?,
        _ => return None,
    };
    let pos = pos.as_array()?;
    let (lon, lat) = (pos.first()?.as_f64()?, pos.get(1)?.as_f64()?);
    if !valid_lat_lon(lat, lon) {
        return None;
    }
    Some(OfficialIncident {
        kind,
        lat: round_coord(lat),
        lon: round_coord(lon),
    })
}

pub struct WzdxFeed {
    name: String,
    url: String,
    api_key: Option<String>,
    client: reqwest::Client,
}

/// HTTP client shared by the feed adapters: 20 s timeout, hub user agent.
/// A feed with an API key gets an https-only client, so the key (in the query
/// string) is never sent in clear text, not even after a redirect to http://.
pub(super) fn http_client(https_only: bool) -> anyhow::Result<reqwest::Client> {
    reqwest::Client::builder()
        .https_only(https_only)
        .timeout(Duration::from_secs(20))
        .user_agent(concat!("private-nav-hub/", env!("CARGO_PKG_VERSION")))
        .build()
        .context("building HTTP client")
}

/// Send a feed request and read the body, refusing more than
/// `MAX_BODY_BYTES`.
pub(super) async fn read_limited(req: reqwest::RequestBuilder) -> anyhow::Result<Vec<u8>> {
    let mut resp = req.send().await?.error_for_status()?;
    if resp
        .content_length()
        .is_some_and(|n| n > MAX_BODY_BYTES as u64)
    {
        bail!("response too large");
    }
    let mut body = Vec::new();
    while let Some(chunk) = resp.chunk().await? {
        if body.len() + chunk.len() > MAX_BODY_BYTES {
            bail!("response too large");
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

impl WzdxFeed {
    pub fn new(name: String, url: String, api_key: Option<String>) -> anyhow::Result<Self> {
        Ok(WzdxFeed {
            client: http_client(api_key.is_some())?,
            name,
            url,
            api_key,
        })
    }
}

#[async_trait]
impl FeedAdapter for WzdxFeed {
    fn name(&self) -> &str {
        &self.name
    }

    async fn fetch(&self) -> anyhow::Result<Vec<OfficialIncident>> {
        let mut req = self.client.get(&self.url);
        if let Some(key) = &self.api_key {
            req = req.query(&[("api_key", key)]);
        }
        let body = read_limited(req).await?;
        // Parsing a large feed is CPU-bound; keep it off the async workers.
        tokio::task::spawn_blocking(move || parse_wzdx(std::str::from_utf8(&body)?)).await?
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_sample() {
        let v = parse_wzdx(include_str!("../../tests/fixtures/wzdx_sample.geojson")).unwrap();
        assert_eq!(v.len(), 2);
        assert_eq!(v[0].kind, ReportType::Construction);
        assert_eq!(v[1].kind, ReportType::Closed);
        // LineString: middle coordinate; MultiPoint: first point ([lon, lat] order).
        assert_eq!((v[0].lat, v[0].lon), (47.601, -122.331));
        assert_eq!((v[1].lat, v[1].lon), (47.62, -122.35));
    }

    #[test]
    fn garbage_is_error() {
        assert!(parse_wzdx("not json").is_err());
        assert!(parse_wzdx(r#"{"type":"Feature"}"#).is_err());
    }

    #[test]
    fn detour_is_closed_and_bad_coords_skipped() {
        let json = r#"{"type":"FeatureCollection","features":[
          {"properties":{"core_details":{"event_type":"detour"}},
           "geometry":{"type":"MultiPoint","coordinates":[[10.0,50.0]]}},
          {"properties":{"core_details":{"event_type":"detour"}},
           "geometry":{"type":"MultiPoint","coordinates":[[10.0,95.0]]}},
          {"properties":{"core_details":{"event_type":"other"}},
           "geometry":{"type":"MultiPoint","coordinates":[[10.0,50.0]]}}]}"#;
        let v = parse_wzdx(json).unwrap();
        assert_eq!(v.len(), 1);
        assert_eq!(v[0].kind, ReportType::Closed);
    }

    #[test]
    fn features_but_none_usable_is_error() {
        // Schema drift: features present but none parse. Must be an error so the
        // last good rows are kept.
        let json = r#"{"type":"FeatureCollection","features":[
          {"properties":{"core_details":{"event_type":"other"}},
           "geometry":{"type":"MultiPoint","coordinates":[[10.0,50.0]]}},
          {"properties":{"event_type":"work-zone"},
           "geometry":{"type":"MultiPoint","coordinates":[[10.0,50.0]]}}]}"#;
        assert!(parse_wzdx(json).is_err());
    }

    #[test]
    fn empty_collection_is_ok() {
        let v = parse_wzdx(r#"{"type":"FeatureCollection","features":[]}"#).unwrap();
        assert!(v.is_empty());
    }
}
