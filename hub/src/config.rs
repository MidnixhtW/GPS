//! Hub configuration, loaded from a TOML file.

use anyhow::{bail, Context};
use serde::Deserialize;
use std::collections::HashSet;
use std::path::Path;

#[derive(Debug, Clone, Deserialize)]
pub struct Config {
    pub name: String,
    pub listen: String,
    pub database: String,
    /// GeoJSON Polygon or MultiPolygon describing the area this hub covers.
    pub coverage: serde_json::Value,
    pub services: Services,
    #[serde(default)]
    pub feeds: Vec<FeedConfig>,
    /// Whether to take the client IP from a reverse proxy header (rate limiting).
    #[serde(default)]
    pub trust_proxy: bool,
    /// URL of this hub's source code, published in `/.well-known/private-nav`
    /// (AGPL-3.0 section 13: offer the source to network users).
    #[serde(default)]
    pub source: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct Services {
    pub routing: String,
    pub tiles: String,
    pub search: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct FeedConfig {
    /// Feed adapter kind, currently only "wzdx".
    pub kind: String,
    pub name: String,
    pub url: String,
    pub api_key: Option<String>,
}

pub fn load(path: &Path) -> anyhow::Result<Config> {
    let text = std::fs::read_to_string(path)
        .with_context(|| format!("reading config {}", path.display()))?;
    let config: Config = toml::from_str(&text).context("parsing config")?;
    match config.coverage.get("type").and_then(|t| t.as_str()) {
        Some("Polygon") | Some("MultiPolygon") => {}
        _ => bail!("coverage must be a GeoJSON Polygon or MultiPolygon"),
    }
    // Official rows are keyed by feed name, so names must be unique.
    let mut names = HashSet::new();
    for feed in &config.feeds {
        if !names.insert(feed.name.as_str()) {
            bail!("duplicate feed name {:?}", feed.name);
        }
    }
    Ok(config)
}
