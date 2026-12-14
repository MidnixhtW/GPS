//! 511 Events API adapter (IBI platform: 511GA and other states' 511
//! systems). Field names follow the 511GA developer docs; confirm them
//! against a live response on the first real host (see bundle/VERIFY.md).

use super::wzdx::{http_client, read_limited};
use super::{FeedAdapter, OfficialIncident};
use crate::geo::{round_coord, valid_lat_lon};
use crate::reports::model::ReportType;
use anyhow::{bail, Context};
use async_trait::async_trait;
use serde_json::Value;

/// Parse a 511 Events API response (a JSON array of events). Unusable events
/// are skipped, but items present and none usable is an error (likely a
/// schema change), as for WZDx. An empty array is Ok.
pub fn parse_ibi511(json: &str) -> anyhow::Result<Vec<OfficialIncident>> {
    let root: Value = serde_json::from_str(json).context("invalid JSON")?;
    let events = root.as_array().context("not a JSON array of events")?;
    let incidents: Vec<_> = events.iter().filter_map(parse_event).collect();
    if incidents.is_empty() && !events.is_empty() {
        bail!("no usable events");
    }
    Ok(incidents)
}

fn parse_event(e: &Value) -> Option<OfficialIncident> {
    let full_closure = e.get("IsFullClosure").and_then(Value::as_bool) == Some(true);
    let kind = match e.get("EventType")?.as_str()? {
        "roadwork" if full_closure => ReportType::Closed,
        "roadwork" => ReportType::Construction,
        "closures" => ReportType::Closed,
        "accidentsAndIncidents" => {
            let sub = e
                .get("EventSubType")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_lowercase();
            if sub.contains("disabled") || sub.contains("stall") {
                ReportType::Stalled
            } else if sub.contains("debris") || sub.contains("hazard") {
                ReportType::Hazard
            } else {
                ReportType::Crash
            }
        }
        _ => return None,
    };
    let lat = e.get("Latitude")?.as_f64()?;
    let lon = e.get("Longitude")?.as_f64()?;
    if !valid_lat_lon(lat, lon) {
        return None;
    }
    Some(OfficialIncident {
        kind,
        lat: round_coord(lat),
        lon: round_coord(lon),
    })
}

pub struct Ibi511Feed {
    name: String,
    url: String,
    api_key: String,
    client: reqwest::Client,
}

impl Ibi511Feed {
    pub fn new(name: String, url: String, api_key: String) -> anyhow::Result<Self> {
        Ok(Ibi511Feed {
            name,
            url,
            api_key,
            client: http_client(true)?,
        })
    }

    /// `GET {url}?key={api_key}&format=json`.
    fn request(&self) -> reqwest::RequestBuilder {
        self.client
            .get(&self.url)
            .query(&[("key", self.api_key.as_str()), ("format", "json")])
    }
}

#[async_trait]
impl FeedAdapter for Ibi511Feed {
    fn name(&self) -> &str {
        &self.name
    }

    async fn fetch(&self) -> anyhow::Result<Vec<OfficialIncident>> {
        let body = read_limited(self.request()).await?;
        tokio::task::spawn_blocking(move || parse_ibi511(std::str::from_utf8(&body)?)).await?
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::FeedConfig;
    use crate::feeds::adapters_from_config;
    use crate::reports::model::ReportType;

    /// A keyed feed never sends its key over plain HTTP, not even when the
    /// configured URL (or a redirect) points at http://.
    #[tokio::test]
    async fn keyed_feed_refuses_plain_http() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let url = format!("http://{}/api", listener.local_addr().unwrap());
        let feed = Ibi511Feed::new("t".into(), url, "SECRETKEY".into()).unwrap();
        assert!(feed.fetch().await.is_err());
        assert!(
            listener.accept().is_err(),
            "the key must not reach a plain-HTTP server"
        );
    }

    #[test]
    fn parses_sample() {
        let v = parse_ibi511(include_str!("../../tests/fixtures/ibi511_sample.json")).unwrap();
        let kinds: Vec<_> = v.iter().map(|i| i.kind).collect();
        assert_eq!(
            kinds,
            vec![
                ReportType::Construction,
                ReportType::Closed,
                ReportType::Closed,
                ReportType::Stalled,
                ReportType::Crash
            ]
        );
        assert_eq!((v[0].lat, v[0].lon), (33.749, -84.388));
    }

    #[test]
    fn hazard_subtypes() {
        let v = parse_ibi511(
            r#"[{"EventType":"accidentsAndIncidents","EventSubType":"Debris on roadway","Latitude":33.75,"Longitude":-84.39},
                {"EventType":"accidentsAndIncidents","EventSubType":"STALLED truck","Latitude":33.75,"Longitude":-84.39}]"#,
        )
        .unwrap();
        assert_eq!(
            v.iter().map(|i| i.kind).collect::<Vec<_>>(),
            vec![ReportType::Hazard, ReportType::Stalled]
        );
    }

    #[test]
    fn not_an_array_is_error() {
        assert!(parse_ibi511(r#"{"error":"bad key"}"#).is_err());
        assert!(parse_ibi511("<html>").is_err());
        assert!(parse_ibi511("[]").unwrap().is_empty());
    }

    #[test]
    fn bad_coordinates_skipped() {
        let v = parse_ibi511(
            r#"[{"EventType":"roadwork","Latitude":33.75,"Longitude":-84.39},
                {"EventType":"roadwork","Latitude":"x","Longitude":-84.39},
                {"EventType":"roadwork","Latitude":95.0,"Longitude":-84.39}]"#,
        )
        .unwrap();
        assert_eq!(v.len(), 1);
    }

    #[test]
    fn items_but_none_usable_is_error() {
        assert!(parse_ibi511(
            r#"[{"EventType":"specialEvents","Latitude":33.75,"Longitude":-84.39}]"#
        )
        .is_err());
    }

    #[test]
    fn request_carries_key_and_format() {
        let f = Ibi511Feed::new(
            "511GA".into(),
            "https://511ga.example/api/v2/get/event".into(),
            "k1".into(),
        )
        .unwrap();
        let req = f.request().build().unwrap();
        assert_eq!(
            req.url().as_str(),
            "https://511ga.example/api/v2/get/event?key=k1&format=json"
        );
    }

    #[test]
    fn ibi511_requires_key() {
        let cfg = |api_key: Option<&str>| FeedConfig {
            kind: "ibi511".into(),
            name: "511GA".into(),
            url: "https://511ga.example/api/v2/get/event".into(),
            api_key: api_key.map(Into::into),
        };
        let err = adapters_from_config(&[cfg(None)])
            .err()
            .unwrap()
            .to_string();
        assert!(err.contains("511GA") && err.contains("api_key"), "{err}");
        assert_eq!(adapters_from_config(&[cfg(Some("k"))]).unwrap().len(), 1);
    }
}
