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
    /// Map services this server publishes; all absent on a hub-only server (spec §7.1).
    #[serde(default)]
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
    /// Live traffic: segment index and Valhalla traffic file (server bundle).
    #[serde(default)]
    pub traffic: Option<TrafficConfig>,
    /// Map build facts published in server info and on the status page.
    #[serde(default)]
    pub map: Option<MapConfig>,
    /// Whether the app may offer speed and red-light camera alerts here. Off
    /// unless the host says warning of cameras is legal in this area.
    #[serde(default)]
    pub camera_alerts: bool,
    /// Segment lists from the signed pack catalog (spec §7.1), so v2 apps' key items are known here.
    #[serde(default)]
    pub packs: Option<PacksConfig>,
}

/// `[packs]`: where the signed catalog is and which keys may sign it; which packs' segment lists to keep, how many
/// versions of each, how often to refresh, and the folder the hub writes them to (it writes nowhere else).
#[derive(Debug, Clone, Deserialize)]
pub struct PacksConfig {
    pub catalog: String,
    pub public_keys: Vec<PackPublicKey>,
    pub ids: Vec<String>,
    #[serde(default = "default_refresh_hours")]
    pub refresh_hours: u64,
    #[serde(default = "default_keep")]
    pub keep: usize,
    pub dir: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct PackPublicKey {
    pub key_id: String,
    /// Base64 of the 32-byte Ed25519 public key (`tools/pack-key.sh new` prints it).
    pub public_key: String,
}

fn default_refresh_hours() -> u64 {
    24
}

fn default_keep() -> usize {
    2
}

/// A pack id as packs/README.md allows: lowercase letters, digits and `-`, starting with a letter or digit.
pub fn is_pack_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && !s.starts_with('-')
        && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
}

/// The catalog may be fetched over https only; plain http only on this machine (tests, a local mirror).
fn catalog_url_allowed(url: &str) -> bool {
    url.starts_with("https://")
        || ["http://127.0.0.1:", "http://127.0.0.1/", "http://localhost:", "http://localhost/"]
            .iter()
            .any(|p| url.starts_with(p))
}

#[derive(Debug, Clone, Deserialize)]
pub struct TrafficConfig {
    /// Path to `segments.csv` written by setup.
    pub segments: String,
    /// Path to Valhalla's `traffic.tar`; modified in place only.
    pub file: String,
    #[serde(default = "default_interval_secs")]
    pub interval_secs: u64,
}

fn default_interval_secs() -> u64 {
    120
}

#[derive(Debug, Clone, Deserialize)]
pub struct MapConfig {
    /// Path to `build.json` written by setup.
    pub build_info: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct Services {
    /// Routing, map tiles and search: set on a full server, absent on a hub-only one.
    #[serde(default)]
    pub routing: Option<String>,
    #[serde(default)]
    pub tiles: Option<String>,
    #[serde(default)]
    pub search: Option<String>,
    /// Base URL of the segment tiles for the running map build.
    #[serde(default)]
    pub segments: Option<String>,
    /// Base URL of the place tiles (fuel, charging, parking, cameras) for the
    /// running map build.
    #[serde(default)]
    pub places: Option<String>,
    /// A pack mirror's signed catalog on this server's own host (spec §7.1); absent when it mirrors none.
    #[serde(default)]
    pub packs: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct FeedConfig {
    /// Feed adapter kind: "wzdx" or "ibi511".
    pub kind: String,
    pub name: String,
    pub url: String,
    pub api_key: Option<String>,
}

/// A TOML error as "line N: message", without the source snippet `toml`
/// prints (the line may hold an api_key) and without quoted values.
fn describe(text: &str, e: &toml::de::Error) -> String {
    let line = e
        .span()
        .map(|s| text[..s.start.min(text.len())].matches('\n').count() + 1);
    let mut message = String::new();
    let mut quoted = None;
    for c in e.message().chars() {
        match (quoted, c) {
            (None, '"' | '\'') => {
                quoted = Some(c);
                message.push_str("\"…\"");
            }
            (Some(q), c) if c == q => quoted = None,
            (Some(_), _) => {}
            (None, c) => message.push(c),
        }
    }
    let message = message.lines().next().unwrap_or("").trim();
    match line {
        Some(n) => format!("line {n}: {message}"),
        None => format!("line unknown: {message}"),
    }
}

pub fn load(path: &Path) -> anyhow::Result<Config> {
    let text = std::fs::read_to_string(path)
        .with_context(|| format!("reading config {}", path.display()))?;
    let config: Config = toml::from_str(&text)
        .map_err(|e| anyhow::anyhow!("parsing config: {}", describe(&text, &e)))?;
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
        // An API key in a query string must never travel in clear text.
        if feed.api_key.is_some() && !feed.url.starts_with("https://") {
            bail!(
                "feed {:?} has an api_key, so its url must start with https://",
                feed.name
            );
        }
    }
    if config
        .traffic
        .as_ref()
        .is_some_and(|t| t.interval_secs == 0)
    {
        bail!("traffic.interval_secs must be at least 1");
    }
    if let Some(p) = &config.packs {
        if !catalog_url_allowed(&p.catalog) {
            bail!("packs.catalog must start with https://");
        }
        if p.public_keys.is_empty() {
            bail!("packs.public_keys needs at least one key");
        }
        for k in &p.public_keys {
            if crate::packs::decode_public_key(&k.public_key).is_none() {
                bail!("packs.public_keys: key {:?} is not a base64 Ed25519 public key", k.key_id);
            }
        }
        if p.ids.is_empty() || !p.ids.iter().all(|i| is_pack_id(i)) {
            bail!("packs.ids must list pack ids (lowercase letters, digits and -)");
        }
        if p.refresh_hours == 0 || p.keep == 0 {
            bail!("packs.refresh_hours and packs.keep must be at least 1");
        }
        if p.dir.trim().is_empty() {
            bail!("packs.dir must be set");
        }
    }
    Ok(config)
}

#[cfg(test)]
mod tests {
    use super::*;

    const BASE: &str = r#"
name = "T"
listen = "127.0.0.1:0"
database = ":memory:"
[coverage]
type = "Polygon"
coordinates = [[[0.0, 0.0], [1.0, 0.0], [1.0, 1.0], [0.0, 0.0]]]
[services]
routing = "https://r"
tiles = "https://t"
search = "https://s"
"#;

    fn load_str(extra: &str) -> anyhow::Result<Config> {
        let dir = std::env::temp_dir().join(format!("hubcfg-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("hub.toml");
        std::fs::write(&path, format!("{BASE}{extra}")).unwrap();
        let r = load(&path);
        std::fs::remove_dir_all(&dir).unwrap();
        r
    }

    #[test]
    fn api_key_requires_https() {
        let feed = |url: &str| {
            format!(
                "[[feeds]]\nkind = \"wzdx\"\nname = \"DOT\"\nurl = \"{url}\"\napi_key = \"k\"\n"
            )
        };
        let err = load_str(&feed("http://x.test/f")).unwrap_err().to_string();
        assert!(err.contains("https") && err.contains("DOT"), "{err}");
        load_str(&feed("https://x.test/f")).unwrap();
    }

    /// A TOML error is printed at startup; it must never echo the line it
    /// points at, which may hold a feed's api_key.
    #[test]
    fn parse_errors_never_show_the_api_key() {
        for bad in [
            "[[feeds]]\nkind = \"ibi511\"\nname = \"GA\"\nurl = \"https://x\"\napi_key = \"SUPERSECRETKEY\" junk\n",
            "[[feeds]]\nkind = \"ibi511\"\nname = \"GA\"\nurl = \"https://x\"\napi_key = \"SUPERSECRETKEY\n",
            "[[feeds]]\nkind = 5\nname = \"GA\"\nurl = \"https://x\"\napi_key = \"SUPERSECRETKEY\"\n",
            "[[feeds]]\nkind = \"ibi511\"\nname = \"GA\"\nurl = \"https://x\"\napi_key = \"SUPERSECRETKEY\"\napi_key = \"SUPERSECRETKEY\"\n",
            "[[feeds]]\nkind = \"ibi511\"\nname = \"GA\"\nurl = \"https://x\"\napi_key = 'SUPERSECRETKEY' junk\n",
        ] {
            let err = format!("{:#}", load_str(bad).unwrap_err());
            assert!(!err.contains("SUPERSECRET"), "{err}");
            assert!(err.contains("line "), "{err}");
        }
    }

    #[test]
    fn traffic_defaults_interval() {
        let c = load_str("[traffic]\nsegments = \"s.csv\"\nfile = \"t.tar\"\n").unwrap();
        let t = c.traffic.unwrap();
        assert_eq!(
            (t.segments.as_str(), t.file.as_str(), t.interval_secs),
            ("s.csv", "t.tar", 120)
        );
        assert!(c.map.is_none() && c.services.segments.is_none());
    }

    #[test]
    fn hub_only_config_needs_no_services() {
        let text = BASE.split("[services]").next().unwrap();
        let c: Config = toml::from_str(text).unwrap();
        assert!(c.services.routing.is_none() && c.services.tiles.is_none() && c.services.search.is_none());
        let c: Config = toml::from_str(&format!("{text}[services]\npacks = \"https://h/packs/catalog.json\"\n")).unwrap();
        assert_eq!(c.services.packs.as_deref(), Some("https://h/packs/catalog.json"));
        assert!(c.services.routing.is_none());
    }

    #[test]
    fn map_and_segments_load() {
        let c = load_str("[map]\nbuild_info = \"/data/build.json\"\n").unwrap();
        assert_eq!(c.map.unwrap().build_info, "/data/build.json");
        let text = BASE.replace(
            "search = \"https://s\"",
            "search = \"https://s\"\nsegments = \"https://g\"",
        );
        let c: Config = toml::from_str(&text).unwrap();
        assert_eq!(c.services.segments.as_deref(), Some("https://g"));
    }

    const PACKS: &str = "[packs]\ncatalog = \"https://github.com/o/r/releases/download/packs/catalog.json\"\n\
        public_keys = [{ key_id = \"pn-2027a\", public_key = \"M/zTi93fbTxnjA/IHEKr46sbuE9AA+ceN0K8L3Yo9E0=\" }]\n\
        ids = [\"georgia\"]\ndir = \"/data/packs\"\n";

    #[test]
    fn packs_defaults_and_checks() {
        let p = load_str(PACKS).unwrap().packs.unwrap();
        assert_eq!((p.refresh_hours, p.keep, p.ids.as_slice()), (24, 2, &["georgia".to_string()][..]));
        assert_eq!(p.public_keys[0].key_id, "pn-2027a");
        for (from, to) in [
            ("https://github.com", "http://github.com"),
            ("M/zTi93fbTxnjA/IHEKr46sbuE9AA+ceN0K8L3Yo9E0=", "not-a-key"),
            ("[\"georgia\"]", "[\"../x\"]"),
            ("[\"georgia\"]", "[]"),
            ("dir = \"/data/packs\"", "dir = \"/data/packs\"\nkeep = 0"),
        ] {
            assert!(load_str(&PACKS.replace(from, to)).is_err(), "{to}");
        }
        load_str(&PACKS.replace("https://github.com/o/r/releases/download/packs", "http://127.0.0.1:8000")).unwrap();
    }

    #[test]
    fn example_still_loads() {
        let c = load(Path::new("hub.example.toml")).unwrap();
        assert!(c.traffic.is_none() && c.map.is_none() && c.packs.is_none());
    }
}
