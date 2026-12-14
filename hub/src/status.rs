//! Operator status: map build facts, traffic writer state and feed health.
//! Holds aggregate facts only: nothing per user, no coordinates, no IPs.

use crate::feeds::FeedHealth;
use anyhow::Context;
use serde::{Deserialize, Serialize};
use std::fmt::Write;
use std::path::Path;
use std::sync::Mutex;

/// Map build facts written by setup to `build.json`.
#[derive(Debug, Deserialize, Serialize, Clone, PartialEq)]
pub struct BuildInfo {
    pub version: String,
    pub state: String,
    pub osm_timestamp: Option<String>,
    pub built_at: String,
}

pub fn load_build_info(path: &Path) -> anyhow::Result<BuildInfo> {
    let text = std::fs::read_to_string(path)
        .with_context(|| format!("reading build info {}", path.display()))?;
    serde_json::from_str(&text).with_context(|| format!("parsing build info {}", path.display()))
}

#[derive(Clone, Debug, Serialize, Default)]
pub struct TrafficStatus {
    pub enabled: bool,
    pub last_write_minute: Option<i64>,
    pub edges_set: usize,
}

pub struct StatusState {
    pub build: Option<BuildInfo>,
    pub started_minute: i64,
    pub traffic: Mutex<TrafficStatus>,
    pub feeds: Mutex<Vec<FeedHealth>>,
    /// Pack segment lists in use (`[packs]`); empty when not configured.
    pub segment_lists: Mutex<crate::packs::ListsStatus>,
}

impl StatusState {
    pub fn new(build: Option<BuildInfo>, started_minute: i64, feeds: Vec<FeedHealth>) -> Self {
        Self {
            build,
            started_minute,
            traffic: Mutex::new(TrafficStatus::default()),
            feeds: Mutex::new(feeds),
            segment_lists: Mutex::new(crate::packs::ListsStatus::default()),
        }
    }
}

/// Everything the status page shows, gathered once per request.
#[derive(Serialize)]
pub struct StatusReport {
    pub name: String,
    pub version: String,
    pub started_minute: i64,
    pub map_data: Option<BuildInfo>,
    pub traffic: TrafficStatus,
    pub segment_lists: crate::packs::ListsStatus,
    pub counts: Counts,
    pub feeds: Vec<FeedHealth>,
}

#[derive(Serialize)]
pub struct Counts {
    pub user_reports: usize,
    pub official_incidents: usize,
    pub speed_segments: usize,
}

fn escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            c => out.push(c),
        }
    }
    out
}

/// Format minutes since the Unix epoch as `YYYY-MM-DD HH:MM UTC`.
pub fn format_minute(minute: i64) -> String {
    let days = minute.div_euclid(1440);
    let rem = minute.rem_euclid(1440);
    // Civil-from-days (Howard Hinnant's algorithm).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02} {:02}:{:02} UTC", rem / 60, rem % 60)
}

fn opt_minute(m: Option<i64>) -> String {
    m.map_or_else(|| "never".to_string(), format_minute)
}

impl StatusReport {
    /// Plain HTML: no scripts, no external resources.
    pub fn to_html(&self) -> String {
        let mut h = String::new();
        let name = escape(&self.name);
        let _ = write!(
            h,
            "<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">\
             <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\
             <title>{name} status</title>\
             <style>body{{font-family:system-ui,sans-serif;max-width:46rem;margin:2rem auto;padding:0 1rem;line-height:1.5}}\
             table{{border-collapse:collapse}}td,th{{padding:.2rem .8rem .2rem 0;text-align:left;vertical-align:top}}\
             h2{{margin-top:1.6rem}}</style></head><body>\n<h1>{name}</h1>\n\
             <p>Hub version {} &middot; running since {}</p>\n",
            escape(&self.version),
            format_minute(self.started_minute)
        );
        h.push_str("<h2>Map data</h2>\n");
        match &self.map_data {
            Some(b) => {
                let _ = writeln!(
                    h,
                    "<table><tr><th>State</th><td>{}</td></tr>\
                     <tr><th>OpenStreetMap data from</th><td>{}</td></tr>\
                     <tr><th>Built</th><td>{}</td></tr>\
                     <tr><th>Version</th><td>{}</td></tr></table>",
                    escape(&b.state),
                    escape(b.osm_timestamp.as_deref().unwrap_or("unknown")),
                    escape(&b.built_at),
                    escape(&b.version)
                );
            }
            None => h.push_str("<p>Not configured.</p>\n"),
        }
        let t = &self.traffic;
        let _ = write!(
            h,
            "<h2>Live traffic</h2>\n<table><tr><th>Writing to router</th><td>{}</td></tr>\
             <tr><th>Last write</th><td>{}</td></tr>\
             <tr><th>Road segments with a live speed</th><td>{}</td></tr></table>\n",
            if t.enabled { "on" } else { "off" },
            opt_minute(t.last_write_minute),
            t.edges_set
        );
        if !self.segment_lists.lists.is_empty() {
            let lists: Vec<String> = self
                .segment_lists
                .lists
                .iter()
                .map(|(id, versions)| format!("{} {}", escape(id), escape(&versions.join(", "))))
                .collect();
            let _ = writeln!(
                h,
                "<p>Segment lists: {} (refreshed {})</p>",
                lists.join("; "),
                opt_minute(self.segment_lists.refreshed_minute)
            );
        }
        let c = &self.counts;
        let _ = write!(
            h,
            "<h2>Now</h2>\n<table><tr><th>Visible user reports</th><td>{}</td></tr>\
             <tr><th>Official incidents</th><td>{}</td></tr>\
             <tr><th>Road segments with published speeds</th><td>{}</td></tr></table>\n",
            c.user_reports, c.official_incidents, c.speed_segments
        );
        h.push_str("<h2>Official feeds</h2>\n");
        if self.feeds.is_empty() {
            h.push_str("<p>None configured.</p>\n");
        } else {
            h.push_str(
                "<table><tr><th>Feed</th><th>Kind</th><th>Last attempt</th><th>Result</th>\
                 <th>Last success</th><th>Incidents</th></tr>\n",
            );
            for f in &self.feeds {
                let result = match f.last_ok {
                    Some(true) => "ok",
                    Some(false) => "failed",
                    None => "not yet tried",
                };
                let _ = writeln!(
                    h,
                    "<tr><td>{}</td><td>{}</td><td>{}</td><td>{}</td><td>{}</td><td>{}</td></tr>",
                    escape(&f.name),
                    escape(&f.kind),
                    opt_minute(f.last_attempt_minute),
                    result,
                    opt_minute(f.last_success_minute),
                    f.incidents
                );
            }
            h.push_str("</table>\n");
        }
        h.push_str("<p>This page shows totals only: nothing about any user.</p>\n</body></html>\n");
        h
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shows_segment_lists() {
        let report = |lists: crate::packs::Lists| StatusReport {
            name: "H".into(),
            version: "1".into(),
            started_minute: 0,
            map_data: None,
            traffic: TrafficStatus::default(),
            segment_lists: crate::packs::ListsStatus { lists, refreshed_minute: Some(1_797_141_600 / 60) },
            counts: Counts { user_reports: 0, official_incidents: 0, speed_segments: 0 },
            feeds: vec![],
        };
        let html = report(vec![("georgia".into(), vec!["2027-01-02".into(), "2026-12-02".into()])]).to_html();
        assert!(html.contains("Segment lists: georgia 2027-01-02, 2026-12-02 (refreshed 2026-12-13 06:00 UTC)"), "{html}");
        assert!(!report(vec![]).to_html().contains("Segment lists"));
    }

    #[test]
    fn formats_minutes() {
        assert_eq!(format_minute(0), "1970-01-01 00:00 UTC");
        // 2026-12-13 06:00 UTC = 1797141600 s (checked with date -u)
        assert_eq!(format_minute(1_797_141_600 / 60), "2026-12-13 06:00 UTC");
        assert_eq!(format_minute(951_782_400 / 60 + 61), "2000-02-29 01:01 UTC");
    }

    #[test]
    fn escapes_html() {
        assert_eq!(
            escape("<a href='x'>&\"</a>"),
            "&lt;a href=&#39;x&#39;&gt;&amp;&quot;&lt;/a&gt;"
        );
    }

    #[test]
    fn loads_build_info() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("build.json");
        std::fs::write(&p, r#"{"version":"g-1","state":"georgia","osm_timestamp":null,"built_at":"2026-12-14T06:00:00Z","valhalla_version":"3.9.3"}"#).unwrap();
        let b = load_build_info(&p).unwrap();
        assert_eq!((b.version.as_str(), b.osm_timestamp), ("g-1", None));
        std::fs::write(&p, "{}").unwrap();
        assert!(load_build_info(&p).is_err());
    }
}
