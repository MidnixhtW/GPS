//! Segment lists from the signed pack catalog (spec §7.1, `[packs]`). The hub reads the catalog, checks its Ed25519
//! signature against the configured keys, reads each configured pack's manifest (signed too), downloads the hub's
//! segment list (`role = "hub"`, `segments.csv.gz`), checks it against the manifest's hashes, and keeps the newest
//! `keep` versions of each pack under `dir`. The API's segment index is then the union of the bundle's own
//! `segments.csv` and those lists, swapped in whole. Anything that doesn't verify leaves the current index as it is.
//!
//! Log lines name the step that failed and the pack id, never a URL (a URL could carry a query).

use crate::config::{is_pack_id, PacksConfig};
use crate::traffic::{SegmentIndex, SharedIndex};
use base64::Engine;
use ed25519_dalek::{Signature, VerifyingKey};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::Arc;

const MAX_JSON_BYTES: u64 = 1 << 20;
const MAX_SIG_BYTES: u64 = 4 << 10;
/// Biggest segment list accepted, packed or not (Georgia's is about 60 MB unpacked).
const MAX_LIST_BYTES: u64 = 1 << 30;
const SEEN_FILE: &str = "catalog-seen.txt";
/// Connecting may take this long; each read of a response may then stall this long (no bound on the whole download,
/// so a ~15 MB list on a slow uplink still arrives).
const CONNECT_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(30);
const LIST_READ_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(60);
/// While a hub has no list at all, a failed refresh is retried after 15 min, doubling up to `refresh_hours`.
const RETRY_FIRST: std::time::Duration = std::time::Duration::from_secs(15 * 60);

/// Base64 of a 32-byte Ed25519 public key, or None.
pub fn decode_public_key(b64: &str) -> Option<VerifyingKey> {
    let bytes = base64::engine::general_purpose::STANDARD.decode(b64.trim()).ok()?;
    VerifyingKey::from_bytes(&bytes.try_into().ok()?).ok()
}

#[derive(Deserialize)]
struct SigFile {
    alg: String,
    key_id: String,
    sig: String,
}

/// Checks a `.sig` file (`{"alg":"ed25519","key_id","sig"}`, spec §7.2) over the exact bytes of `signed`.
pub fn verify(keys: &HashMap<String, VerifyingKey>, signed: &[u8], sig_file: &[u8]) -> bool {
    let Ok(s) = serde_json::from_slice::<SigFile>(sig_file) else { return false };
    if s.alg != "ed25519" {
        return false;
    }
    let Some(key) = keys.get(&s.key_id) else { return false };
    let Ok(raw) = base64::engine::general_purpose::STANDARD.decode(s.sig.trim()) else { return false };
    let Ok(raw) = <[u8; 64]>::try_from(raw.as_slice()) else { return false };
    key.verify_strict(signed, &Signature::from_bytes(&raw)).is_ok()
}

#[derive(Deserialize)]
struct Catalog {
    format: u32,
    updated: String,
    packs: Vec<CatalogEntry>,
}

#[derive(Deserialize)]
struct CatalogEntry {
    id: String,
    version: String,
    manifest: String,
}

#[derive(Deserialize)]
struct Manifest {
    format: u32,
    id: String,
    version: String,
    built_at: String,
    files: Vec<ManifestFile>,
}

#[derive(Deserialize)]
struct ManifestFile {
    role: String,
    url: String,
    bytes: u64,
    sha256: String,
    compression: String,
    #[serde(default)]
    unpacked_bytes: Option<u64>,
    #[serde(default)]
    unpacked_sha256: Option<String>,
}

/// `YYYY-MM-DDTHH:MM:SSZ`, which sorts as text in time order.
fn is_utc_time(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() == 20
        && b.iter().enumerate().all(|(i, c)| match i {
            4 | 7 => *c == b'-',
            10 => *c == b'T',
            13 | 16 => *c == b':',
            19 => *c == b'Z',
            _ => c.is_ascii_digit(),
        })
}

/// A pack version as a folder name: `YYYY-MM-DD`, optionally `-n` (spec §7.2).
fn is_version(s: &str) -> bool {
    let (date, rest) = s.split_at(s.len().min(10));
    let date_ok = date.len() == 10
        && date.bytes().enumerate().all(|(i, c)| if i == 4 || i == 7 { c == b'-' } else { c.is_ascii_digit() });
    date_ok && (rest.is_empty() || (rest.len() <= 4 && rest.starts_with('-') && rest[1..].bytes().all(|c| c.is_ascii_digit()) && rest.len() > 1))
}

#[cfg(test)]
fn sha_hex(b: &[u8]) -> String {
    Sha256::digest(b).iter().map(|x| format!("{x:02x}")).collect()
}

/// Why a refresh kept the current index. Each has one fixed log line; none names a URL.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RefreshError {
    CatalogUnreachable,
    CatalogSignature,
    CatalogInvalid,
    /// The catalog's `updated` is older than one this hub has already seen (anti-rollback).
    CatalogOlder,
    ManifestUnreachable(String),
    ManifestSignature(String),
    ManifestInvalid(String),
    ListUnreachable(String),
    ListHash(String),
    /// The lists (or the bundle's own index) don't parse as a segment index.
    Index,
    Disk,
}

impl RefreshError {
    pub fn log_line(&self) -> String {
        let pack = |what: &str, id: &str| format!("segment lists: {what} for pack {id}; keeping the current lists");
        match self {
            Self::CatalogUnreachable => "segment lists: catalog unreachable; keeping the current lists, retrying next interval".into(),
            Self::CatalogSignature => "segment lists: catalog signature does not verify; keeping the current lists".into(),
            Self::CatalogInvalid => "segment lists: catalog is not a format 1 catalog; keeping the current lists".into(),
            Self::CatalogOlder => "segment lists: catalog is older than one already seen; ignored".into(),
            Self::ManifestUnreachable(id) => pack("manifest unreachable", id),
            Self::ManifestSignature(id) => pack("manifest signature does not verify", id),
            Self::ManifestInvalid(id) => pack("manifest invalid", id),
            Self::ListUnreachable(id) => pack("segment list unreachable", id),
            Self::ListHash(id) => pack("segment list does not match the manifest", id),
            Self::Index => "segment lists: index does not load; keeping the current lists".into(),
            Self::Disk => "segment lists: cannot write the packs folder; keeping the current lists".into(),
        }
    }
}

/// The lists in use: per pack id, its versions, newest first.
pub type Lists = Vec<(String, Vec<String>)>;

pub struct Refresher {
    cfg: PacksConfig,
    keys: HashMap<String, VerifyingKey>,
    client: reqwest::Client,
    dir: PathBuf,
    own: Option<PathBuf>,
}

impl Refresher {
    /// `own` is the bundle's own `segments.csv` (`[traffic] segments`), loaded first in every index.
    pub fn new(cfg: PacksConfig, own: Option<PathBuf>, client: reqwest::Client) -> anyhow::Result<Self> {
        let keys = cfg
            .public_keys
            .iter()
            .map(|k| {
                decode_public_key(&k.public_key)
                    .map(|v| (k.key_id.clone(), v))
                    .ok_or_else(|| anyhow::anyhow!("packs.public_keys: bad key {:?}", k.key_id))
            })
            .collect::<anyhow::Result<_>>()?;
        let dir = PathBuf::from(&cfg.dir);
        Ok(Self { cfg, keys, client, dir, own })
    }

    /// The client the hub uses: 30 s to connect, 60 s per read, its own user agent, no cookies, https unless the
    /// catalog is local.
    pub fn http_client(cfg: &PacksConfig) -> anyhow::Result<reqwest::Client> {
        Ok(reqwest::Client::builder()
            .https_only(cfg.catalog.starts_with("https://"))
            .connect_timeout(CONNECT_TIMEOUT)
            .read_timeout(LIST_READ_TIMEOUT)
            .user_agent(concat!("private-nav-hub/", env!("CARGO_PKG_VERSION")))
            .build()?)
    }

    async fn get(&self, url: &reqwest::Url, max: u64) -> Option<Vec<u8>> {
        let mut resp = self.client.get(url.clone()).send().await.ok()?;
        if !resp.status().is_success() || resp.content_length().is_some_and(|n| n > max) {
            return None;
        }
        let mut out = Vec::new();
        while let Some(chunk) = resp.chunk().await.ok()? {
            out.extend_from_slice(&chunk);
            if out.len() as u64 > max {
                return None;
            }
        }
        Some(out)
    }

    fn version_dir(&self, id: &str, version: &str) -> PathBuf {
        self.dir.join(id).join(version)
    }

    /// One refresh: download what's new and verified, prune to `keep` versions, and build the union index. The
    /// caller swaps it in; on any error nothing is swapped.
    pub async fn refresh(&self) -> Result<(SegmentIndex, Lists), RefreshError> {
        self.update().await?;
        self.load()
    }

    /// The download half of [`Self::refresh`]: fetches and verifies what's new, prunes, and returns the lists now on
    /// disk. `run` builds a new index only when they differ from the serving one's.
    pub async fn update(&self) -> Result<Lists, RefreshError> {
        let catalog_url = reqwest::Url::parse(&self.cfg.catalog).map_err(|_| RefreshError::CatalogInvalid)?;
        let sig_url = reqwest::Url::parse(&format!("{}.sig", self.cfg.catalog)).map_err(|_| RefreshError::CatalogInvalid)?;
        let bytes = self.get(&catalog_url, MAX_JSON_BYTES).await.ok_or(RefreshError::CatalogUnreachable)?;
        let sig = self.get(&sig_url, MAX_SIG_BYTES).await.ok_or(RefreshError::CatalogUnreachable)?;
        if !verify(&self.keys, &bytes, &sig) {
            return Err(RefreshError::CatalogSignature);
        }
        let catalog: Catalog = serde_json::from_slice(&bytes).map_err(|_| RefreshError::CatalogInvalid)?;
        if catalog.format != 1 || !is_utc_time(&catalog.updated) {
            return Err(RefreshError::CatalogInvalid);
        }
        let seen = std::fs::read_to_string(self.dir.join(SEEN_FILE)).ok().map(|s| s.trim().to_string());
        if seen.as_deref().is_some_and(|s| catalog.updated.as_str() < s) {
            return Err(RefreshError::CatalogOlder);
        }
        for entry in catalog.packs.iter().filter(|e| self.cfg.ids.contains(&e.id)) {
            if !is_pack_id(&entry.id) || !is_version(&entry.version) {
                return Err(RefreshError::ManifestInvalid(entry.id.clone()));
            }
            if self.version_dir(&entry.id, &entry.version).join("segments.csv").is_file() {
                continue;
            }
            self.fetch_version(&catalog_url, entry).await?;
        }
        std::fs::create_dir_all(&self.dir).map_err(|_| RefreshError::Disk)?;
        write_atomic(&self.dir.join(SEEN_FILE), catalog.updated.as_bytes()).map_err(|_| RefreshError::Disk)?;
        self.prune().map_err(|_| RefreshError::Disk)?;
        Ok(self.kept().1)
    }

    async fn fetch_version(&self, catalog_url: &reqwest::Url, entry: &CatalogEntry) -> Result<(), RefreshError> {
        let id = entry.id.clone();
        let invalid = || RefreshError::ManifestInvalid(id.clone());
        let manifest_url = catalog_url.join(&entry.manifest).map_err(|_| invalid())?;
        let sig_url = reqwest::Url::parse(&format!("{manifest_url}.sig")).map_err(|_| invalid())?;
        let bytes = self.get(&manifest_url, MAX_JSON_BYTES).await.ok_or_else(|| RefreshError::ManifestUnreachable(id.clone()))?;
        let sig = self.get(&sig_url, MAX_SIG_BYTES).await.ok_or_else(|| RefreshError::ManifestUnreachable(id.clone()))?;
        if !verify(&self.keys, &bytes, &sig) {
            return Err(RefreshError::ManifestSignature(id));
        }
        let m: Manifest = serde_json::from_slice(&bytes).map_err(|_| invalid())?;
        if m.format != 1 || m.id != entry.id || m.version != entry.version || !is_utc_time(&m.built_at) {
            return Err(invalid());
        }
        let f = m.files.iter().find(|f| f.role == "hub").ok_or_else(invalid)?;
        let gzip = match f.compression.as_str() {
            "gzip" => true,
            "none" => false,
            _ => return Err(invalid()),
        };
        let unpacked_ok = !gzip || (f.unpacked_bytes.is_some_and(|n| n <= MAX_LIST_BYTES) && f.unpacked_sha256.is_some());
        if f.bytes > MAX_LIST_BYTES || !unpacked_ok {
            return Err(invalid());
        }
        let url = manifest_url.join(&f.url).map_err(|_| invalid())?;
        let dir = self.version_dir(&entry.id, &entry.version);
        std::fs::create_dir_all(&dir).map_err(|_| RefreshError::Disk)?;
        // Download and unpack through files, hashing as the bytes pass: neither the packed nor the unpacked list is
        // ever held whole in memory (review I4).
        let packed = dir.join("segments.download");
        let unpacked = dir.join("segments.csv.tmp");
        let result = async {
            let (n, sha) = self.get_to_file(&url, f.bytes, &packed).await.ok_or_else(|| RefreshError::ListUnreachable(id.clone()))?;
            if n != f.bytes || sha != f.sha256 {
                return Err(RefreshError::ListHash(id.clone()));
            }
            let csv_path = if gzip {
                let want = f.unpacked_bytes.unwrap_or(0);
                let src = std::fs::File::open(&packed).map_err(|_| RefreshError::Disk)?;
                let dst = std::fs::File::create(&unpacked).map_err(|_| RefreshError::Disk)?;
                let mut w = HashingWriter::new(std::io::BufWriter::new(dst));
                std::io::copy(&mut flate2::read::GzDecoder::new(std::io::BufReader::new(src)).take(want + 1), &mut w)
                    .map_err(|_| RefreshError::ListHash(id.clone()))?;
                let (n, sha) = w.finish().map_err(|_| RefreshError::Disk)?;
                if n != want || Some(sha) != f.unpacked_sha256 {
                    return Err(RefreshError::ListHash(id.clone()));
                }
                &unpacked
            } else {
                &packed
            };
            // A list that doesn't parse is refused before it is kept.
            let file = std::fs::File::open(csv_path).map_err(|_| RefreshError::Disk)?;
            SegmentIndex::validate_list(file).map_err(|_| RefreshError::Index)?;
            write_atomic(&dir.join("built_at"), m.built_at.as_bytes()).map_err(|_| RefreshError::Disk)?;
            std::fs::rename(csv_path, dir.join("segments.csv")).map_err(|_| RefreshError::Disk)
        }
        .await;
        let _ = std::fs::remove_file(&packed);
        let _ = std::fs::remove_file(&unpacked);
        if result.is_err() {
            // Nothing half-kept: a version folder without segments.csv is never loaded, and is removed here.
            let _ = std::fs::remove_dir_all(&dir);
        }
        result
    }

    /// Streams a response body into [path], at most [max] bytes; returns its length and SHA-256.
    async fn get_to_file(&self, url: &reqwest::Url, max: u64, path: &Path) -> Option<(u64, String)> {
        let mut resp = self.client.get(url.clone()).send().await.ok()?;
        if !resp.status().is_success() || resp.content_length().is_some_and(|n| n > max) {
            return None;
        }
        let mut w = HashingWriter::new(std::io::BufWriter::new(std::fs::File::create(path).ok()?));
        while let Some(chunk) = resp.chunk().await.ok()? {
            std::io::Write::write_all(&mut w, &chunk).ok()?;
            if w.len > max {
                return None;
            }
        }
        w.finish().ok()
    }

    /// Per configured pack, its kept versions on disk, newest (`built_at`) first.
    fn on_disk(&self) -> Vec<(String, Vec<(String, String)>)> {
        self.cfg
            .ids
            .iter()
            .map(|id| {
                let mut v: Vec<(String, String)> = std::fs::read_dir(self.dir.join(id))
                    .into_iter()
                    .flatten()
                    .flatten()
                    .filter_map(|e| {
                        let version = e.file_name().into_string().ok().filter(|v| is_version(v))?;
                        let dir = e.path();
                        let built = std::fs::read_to_string(dir.join("built_at")).ok()?.trim().to_string();
                        (is_utc_time(&built) && dir.join("segments.csv").is_file()).then_some((version, built))
                    })
                    .collect();
                v.sort_by(|a, b| b.1.cmp(&a.1).then(b.0.cmp(&a.0)));
                (id.clone(), v)
            })
            .collect()
    }

    /// Deletes versions past the newest `keep` of each configured pack.
    fn prune(&self) -> std::io::Result<()> {
        for (id, versions) in self.on_disk() {
            for (version, _) in versions.iter().skip(self.cfg.keep) {
                std::fs::remove_dir_all(self.version_dir(&id, version))?;
            }
        }
        Ok(())
    }

    /// The kept segment list files, and the same as status lists.
    fn kept(&self) -> (Vec<PathBuf>, Lists) {
        let mut files = Vec::new();
        let mut lists = Vec::new();
        for (id, versions) in self.on_disk() {
            let kept: Vec<String> = versions.into_iter().take(self.cfg.keep).map(|(v, _)| v).collect();
            files.extend(kept.iter().map(|v| self.version_dir(&id, v).join("segments.csv")));
            if !kept.is_empty() {
                lists.push((id, kept));
            }
        }
        (files, lists)
    }

    /// The union index from what is on disk (used at startup, before any network, and after each refresh).
    pub fn load(&self) -> Result<(SegmentIndex, Lists), RefreshError> {
        let (files, lists) = self.kept();
        if files.is_empty() && self.own.is_none() {
            return Err(RefreshError::Index);
        }
        let index = SegmentIndex::load_many(self.own.as_deref(), &files).map_err(|_| RefreshError::Index)?;
        Ok((index, lists))
    }
}

/// Writes through, counting and hashing what passes.
struct HashingWriter<W: std::io::Write> {
    inner: W,
    sha: Sha256,
    len: u64,
}

impl<W: std::io::Write> HashingWriter<W> {
    fn new(inner: W) -> Self {
        Self { inner, sha: Sha256::new(), len: 0 }
    }

    fn finish(mut self) -> std::io::Result<(u64, String)> {
        self.inner.flush()?;
        Ok((self.len, self.sha.finalize().iter().map(|x| format!("{x:02x}")).collect()))
    }
}

impl<W: std::io::Write> std::io::Write for HashingWriter<W> {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        let n = self.inner.write(buf)?;
        self.sha.update(&buf[..n]);
        self.len += n as u64;
        Ok(n)
    }

    fn flush(&mut self) -> std::io::Result<()> {
        self.inner.flush()
    }
}

/// How long `run` waits before the next refresh. A hub with lists loaded waits `full` (`refresh_hours`) either way;
/// one with none yet (a new hub-only server whose first fetch failed) retries after [RETRY_FIRST], doubling up to
/// `full`, so it doesn't refuse every speed item for a day.
fn next_wait(ok: bool, have_lists: bool, retry: &mut std::time::Duration, full: std::time::Duration) -> std::time::Duration {
    if ok || have_lists {
        *retry = RETRY_FIRST;
        return full;
    }
    let wait = (*retry).min(full);
    *retry = (*retry * 2).min(full);
    wait
}

fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, bytes)?;
    std::fs::rename(&tmp, path)
}

/// What the status page shows: "Segment lists: georgia 2027-01-02, 2026-12-02 (refreshed {time})".
#[derive(Clone, Debug, Default, serde::Serialize)]
pub struct ListsStatus {
    pub lists: Lists,
    pub refreshed_minute: Option<i64>,
}

/// Loads what's on disk, then refreshes every `refresh_hours` (the first at once); a failed refresh logs one line
/// and is tried again at the next interval, or sooner while no list is loaded ([next_wait]). A new index is built
/// only when the kept lists changed, and replaces the shared one whole.
pub async fn run(
    refresher: Refresher,
    shared: Arc<SharedIndex>,
    status: Arc<crate::status::StatusState>,
    clock: Arc<dyn crate::clock::Clock>,
) {
    let mut serving: Option<Lists> = None;
    if let Ok((index, lists)) = refresher.load() {
        shared.set(Some(Arc::new(index)));
        status.segment_lists.lock().unwrap_or_else(|e| e.into_inner()).lists = lists.clone();
        serving = Some(lists);
    }
    let full = std::time::Duration::from_secs(refresher.cfg.refresh_hours * 3600);
    let mut retry = RETRY_FIRST;
    loop {
        let ok = match refresher.update().await {
            Ok(lists) if serving.as_ref() == Some(&lists) => {
                status.segment_lists.lock().unwrap_or_else(|e| e.into_inner()).refreshed_minute = Some(clock.now_minute());
                true
            }
            Ok(_) => match refresher.load() {
                Ok((index, lists)) => {
                    shared.set(Some(Arc::new(index)));
                    let mut s = status.segment_lists.lock().unwrap_or_else(|e| e.into_inner());
                    s.lists = lists.clone();
                    s.refreshed_minute = Some(clock.now_minute());
                    serving = Some(lists);
                    true
                }
                Err(e) => {
                    eprintln!("{}", e.log_line());
                    false
                }
            },
            Err(e) => {
                eprintln!("{}", e.log_line());
                false
            }
        };
        let have_lists = serving.as_ref().is_some_and(|l| !l.is_empty());
        tokio::time::sleep(next_wait(ok, have_lists, &mut retry, full)).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::PackPublicKey;
    use axum::extract::{Path as AxPath, State as AxState};
    use ed25519_dalek::{Signer, SigningKey};
    use std::io::Write;
    use std::sync::Mutex;

    type Files = Arc<Mutex<HashMap<String, Vec<u8>>>>;

    /// A local file server standing in for the release host; paths it was asked for are recorded.
    struct Host {
        files: Files,
        asked: Arc<Mutex<Vec<String>>>,
        base: String,
        key: SigningKey,
    }

    async fn serve(AxState((files, asked)): AxState<(Files, Arc<Mutex<Vec<String>>>)>, AxPath(p): AxPath<String>) -> axum::response::Response {
        use axum::response::IntoResponse;
        asked.lock().unwrap().push(p.clone());
        match files.lock().unwrap().get(&p) {
            Some(b) => b.clone().into_response(),
            None => axum::http::StatusCode::NOT_FOUND.into_response(),
        }
    }

    async fn host() -> Host {
        let files: Files = Arc::default();
        let asked: Arc<Mutex<Vec<String>>> = Arc::default();
        let app = axum::Router::new().route("/{*p}", axum::routing::get(serve)).with_state((files.clone(), asked.clone()));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        Host { files, asked, base, key: SigningKey::from_bytes(&rand::random::<[u8; 32]>()) }
    }

    fn gz(b: &[u8]) -> Vec<u8> {
        let mut e = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
        e.write_all(b).unwrap();
        e.finish().unwrap()
    }

    fn csv(version: &str, keys: &[&str]) -> String {
        let mut s = format!("# version={version}\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n");
        for (i, k) in keys.iter().enumerate() {
            s += &format!("{},0,{},primary,1087,1639,{k}\n", 500 + i, i + 1);
        }
        s
    }

    impl Host {
        fn put(&self, path: &str, bytes: Vec<u8>) {
            self.files.lock().unwrap().insert(path.to_string(), bytes);
        }

        fn sig(&self, bytes: &[u8], key_id: &str) -> Vec<u8> {
            let s = base64::engine::general_purpose::STANDARD.encode(self.key.sign(bytes).to_bytes());
            format!(r#"{{"alg":"ed25519","key_id":"{key_id}","sig":"{s}"}}"#).into_bytes()
        }

        /// Publishes one pack version (manifest, its signature and segment list) under `pack-<id>-<version>/`.
        fn version(&self, id: &str, version: &str, built_at: &str, keys: &[&str]) {
            let list = csv(version, keys).into_bytes();
            let packed = gz(&list);
            let dir = format!("pack-{id}-{version}");
            let m = format!(
                r#"{{"format":1,"id":"{id}","name":"Georgia","version":"{version}","built_at":"{built_at}","files":[
                {{"role":"tiles","name":"tiles.pmtiles","url":"{id}-tiles.pmtiles","bytes":1,"sha256":"{z}","compression":"none"}},
                {{"role":"hub","name":"segments.csv","url":"{id}-segments.csv.gz","bytes":{},"sha256":"{}","compression":"gzip",
                  "unpacked_bytes":{},"unpacked_sha256":"{}","phone":false}}]}}"#,
                packed.len(),
                sha_hex(&packed),
                list.len(),
                sha_hex(&list),
                z = "0".repeat(64)
            )
            .into_bytes();
            self.put(&format!("{dir}/manifest.json.sig"), self.sig(&m, "test"));
            self.put(&format!("{dir}/manifest.json"), m);
            self.put(&format!("{dir}/{id}-segments.csv.gz"), packed);
        }

        /// Publishes a catalog under `packs/` listing the given (id, version) pairs.
        fn catalog(&self, updated: &str, entries: &[(&str, &str)]) {
            let packs: Vec<String> = entries
                .iter()
                .map(|(id, v)| format!(r#"{{"id":"{id}","name":"G","version":"{v}","manifest":"../pack-{id}-{v}/manifest.json","download_bytes":1,"disk_bytes":1,"bbox":[0,0,1,1]}}"#))
                .collect();
            let c = format!(r#"{{"format":1,"updated":"{updated}","packs":[{}]}}"#, packs.join(",")).into_bytes();
            self.put("packs/catalog.json.sig", self.sig(&c, "test"));
            self.put("packs/catalog.json", c);
        }

        fn refresher(&self, dir: &Path, keep: usize) -> Refresher {
            let pub_b64 = base64::engine::general_purpose::STANDARD.encode(self.key.verifying_key().to_bytes());
            let cfg = PacksConfig {
                catalog: format!("{}/packs/catalog.json", self.base),
                public_keys: vec![PackPublicKey { key_id: "test".into(), public_key: pub_b64 }],
                ids: vec!["georgia".into()],
                refresh_hours: 24,
                keep,
                dir: dir.to_string_lossy().into_owned(),
            };
            let client = reqwest::Client::builder().no_proxy().build().unwrap();
            Refresher::new(cfg, None, client).unwrap()
        }
    }

    const K1: &str = "00000000000000c1";
    const K2: &str = "00000000000000c2";
    const K3: &str = "00000000000000c3";

    fn key(k: &str) -> crate::speeds::SegmentKey {
        crate::speeds::SegmentKey::parse(k).unwrap()
    }

    #[test]
    fn signature_vector_verifies() {
        let raw = std::fs::read_to_string(concat!(env!("CARGO_MANIFEST_DIR"), "/../packs/schema/signature-vector.json")).unwrap();
        let v: serde_json::Value = serde_json::from_str(&raw).unwrap();
        let keys: HashMap<String, VerifyingKey> =
            [(v["key_id"].as_str().unwrap().to_string(), decode_public_key(v["public_key"].as_str().unwrap()).unwrap())].into();
        let msg = base64::engine::general_purpose::STANDARD.decode(v["message_b64"].as_str().unwrap()).unwrap();
        let sig = serde_json::to_vec(&v["sig_file"]).unwrap();
        assert!(verify(&keys, &msg, &sig));
        let mut other = msg.clone();
        other[0] ^= 1;
        assert!(!verify(&keys, &other, &sig));
        assert!(!verify(&HashMap::new(), &msg, &sig), "unknown key id");
    }

    #[tokio::test]
    async fn refresh_loads_newest_keep_versions() {
        let h = host().await;
        let dir = tempfile::tempdir().unwrap();
        let r = h.refresher(dir.path(), 2);
        h.version("georgia", "2026-11-02", "2026-11-02T04:00:00Z", &[K1]);
        h.version("georgia", "2026-12-02", "2026-12-02T04:00:00Z", &[K2]);
        h.catalog("2026-12-02T05:00:00Z", &[("georgia", "2026-12-02"), ("georgia", "2026-11-02")]);
        let (ix, lists) = r.refresh().await.unwrap();
        assert_eq!(lists, vec![("georgia".to_string(), vec!["2026-12-02".to_string(), "2026-11-02".to_string()])]);
        assert!(ix.by_key(key(K1)).is_some() && ix.by_key(key(K2)).is_some());
        // A month on, the catalog lists only the new version: the oldest of three goes.
        h.version("georgia", "2027-01-02", "2027-01-02T04:00:00Z", &[K3, K2]);
        h.catalog("2027-01-02T05:00:00Z", &[("georgia", "2027-01-02")]);
        let (ix, lists) = r.refresh().await.unwrap();
        assert_eq!(lists[0].1, ["2027-01-02", "2026-12-02"]);
        assert!(ix.by_key(key(K3)).is_some() && ix.by_key(key(K2)).is_some());
        assert!(ix.by_key(key(K1)).is_none(), "the oldest version is dropped");
        assert!(!dir.path().join("georgia/2026-11-02").exists());
        // Kept versions are not downloaded again.
        let asked = h.asked.lock().unwrap().clone();
        assert_eq!(asked.iter().filter(|p| p.ends_with("2026-12-02/manifest.json")).count(), 1, "{asked:?}");
        // After a restart the lists load from disk, before any network.
        let (ix, _) = h.refresher(dir.path(), 2).load().unwrap();
        assert_eq!(ix.len(), 2);
    }

    #[tokio::test]
    async fn update_reports_unchanged_lists_so_no_index_is_rebuilt() {
        // The daily refresh usually finds nothing new: `run` then keeps the serving index and builds none.
        let h = host().await;
        let dir = tempfile::tempdir().unwrap();
        let r = h.refresher(dir.path(), 2);
        h.version("georgia", "2026-12-02", "2026-12-02T04:00:00Z", &[K1]);
        h.catalog("2026-12-02T05:00:00Z", &[("georgia", "2026-12-02")]);
        let first = r.update().await.unwrap();
        assert_eq!(first, vec![("georgia".to_string(), vec!["2026-12-02".to_string()])]);
        h.catalog("2026-12-03T05:00:00Z", &[("georgia", "2026-12-02")]);
        assert_eq!(r.update().await.unwrap(), first);
    }

    #[test]
    fn a_hub_with_no_lists_retries_soon() {
        let full = std::time::Duration::from_secs(24 * 3600);
        let min = |m: u64| std::time::Duration::from_secs(m * 60);
        let mut retry = RETRY_FIRST;
        // No list loaded yet: 15 min, then doubling, never past the refresh interval.
        assert_eq!(next_wait(false, false, &mut retry, full), min(15));
        assert_eq!(next_wait(false, false, &mut retry, full), min(30));
        assert_eq!(next_wait(false, false, &mut retry, full), min(60));
        for _ in 0..10 {
            next_wait(false, false, &mut retry, full);
        }
        assert_eq!(next_wait(false, false, &mut retry, full), full);
        // With lists loaded, a failure waits the normal interval; a success resets the backoff.
        assert_eq!(next_wait(false, true, &mut retry, full), full);
        assert_eq!(next_wait(true, true, &mut retry, full), full);
        assert_eq!(next_wait(false, false, &mut retry, full), min(15));
    }

    #[test]
    fn http_client_bounds_each_read_not_the_whole_download() {
        // A ~15 MB list on a slow uplink must not hit a whole-request timeout (review minor 5): built without one.
        assert_eq!(LIST_READ_TIMEOUT, std::time::Duration::from_secs(60));
        assert!(Refresher::http_client(&PacksConfig {
            catalog: "https://example.org/packs/catalog.json".into(),
            public_keys: vec![],
            ids: vec![],
            refresh_hours: 24,
            keep: 2,
            dir: "/tmp/x".into(),
        })
        .is_ok());
    }

    async fn good(h: &Host, dir: &Path) -> Refresher {
        let r = h.refresher(dir, 2);
        h.version("georgia", "2026-12-02", "2026-12-02T04:00:00Z", &[K1]);
        h.catalog("2026-12-02T05:00:00Z", &[("georgia", "2026-12-02")]);
        r.refresh().await.unwrap();
        r
    }

    /// The shared index the API reads stays as it was when a refresh fails (what `run` does).
    async fn swap_like_run(r: &Refresher, shared: &SharedIndex) -> Result<(), RefreshError> {
        let (ix, _) = r.refresh().await?;
        shared.set(Some(Arc::new(ix)));
        Ok(())
    }

    #[tokio::test]
    async fn bad_catalog_signature_keeps_current_index() {
        let h = host().await;
        let dir = tempfile::tempdir().unwrap();
        let r = good(&h, dir.path()).await;
        let shared = SharedIndex::new(Some(Arc::new(r.load().unwrap().0)));
        h.version("georgia", "2027-01-02", "2027-01-02T04:00:00Z", &[K2]);
        h.catalog("2027-01-02T05:00:00Z", &[("georgia", "2027-01-02")]);
        // Tamper with the catalog after signing.
        let mut c = h.files.lock().unwrap()["packs/catalog.json"].clone();
        c.push(b' ');
        h.put("packs/catalog.json", c);
        assert_eq!(swap_like_run(&r, &shared).await, Err(RefreshError::CatalogSignature));
        // A signature by a key the hub doesn't trust fails the same way.
        let c = h.files.lock().unwrap()["packs/catalog.json"].clone();
        h.put("packs/catalog.json.sig", h.sig(&c, "someone-else"));
        assert_eq!(swap_like_run(&r, &shared).await, Err(RefreshError::CatalogSignature));
        let ix = shared.current().unwrap();
        assert!(ix.by_key(key(K1)).is_some() && ix.by_key(key(K2)).is_none());
        assert!(!dir.path().join("georgia/2027-01-02").exists());
    }

    #[tokio::test]
    async fn manifest_hash_mismatch_keeps_current_index() {
        let h = host().await;
        let dir = tempfile::tempdir().unwrap();
        let r = good(&h, dir.path()).await;
        let shared = SharedIndex::new(Some(Arc::new(r.load().unwrap().0)));
        h.version("georgia", "2027-01-02", "2027-01-02T04:00:00Z", &[K2]);
        h.catalog("2027-01-02T05:00:00Z", &[("georgia", "2027-01-02")]);
        // Swap the segment list for another one of the same size: its hash differs.
        let p = "pack-georgia-2027-01-02/georgia-segments.csv.gz";
        let other = gz(csv("2027-01-02", &[K3]).as_bytes());
        assert_eq!(other.len(), h.files.lock().unwrap()[p].len());
        h.put(p, other);
        assert_eq!(swap_like_run(&r, &shared).await, Err(RefreshError::ListHash("georgia".into())));
        // A manifest whose signature fails is refused too.
        let mpath = "pack-georgia-2027-01-02/manifest.json";
        let mut m = h.files.lock().unwrap()[mpath].clone();
        m.push(b'\n');
        h.put(mpath, m);
        assert_eq!(swap_like_run(&r, &shared).await, Err(RefreshError::ManifestSignature("georgia".into())));
        let ix = shared.current().unwrap();
        assert!(ix.by_key(key(K1)).is_some() && ix.by_key(key(K3)).is_none());
        assert!(!dir.path().join("georgia/2027-01-02").exists());
    }

    #[tokio::test]
    async fn catalog_older_than_seen_ignored() {
        let h = host().await;
        let dir = tempfile::tempdir().unwrap();
        let r = good(&h, dir.path()).await;
        // A replayed older catalog (one that still lists a version the hub dropped, say) is ignored.
        h.version("georgia", "2026-10-02", "2026-10-02T04:00:00Z", &[K3]);
        h.catalog("2026-10-02T05:00:00Z", &[("georgia", "2026-10-02")]);
        assert_eq!(r.refresh().await.err(), Some(RefreshError::CatalogOlder));
        assert!(!dir.path().join("georgia/2026-10-02").exists());
        // Also after a restart: what was seen is kept in the packs folder.
        assert_eq!(h.refresher(dir.path(), 2).refresh().await.err(), Some(RefreshError::CatalogOlder));
        // The same catalog again is fine.
        h.catalog("2026-12-02T05:00:00Z", &[("georgia", "2026-12-02")]);
        r.refresh().await.unwrap();
    }

    #[tokio::test]
    async fn unreachable_catalog_retries_next_interval_and_logs_no_url_query() {
        let h = host().await;
        let dir = tempfile::tempdir().unwrap();
        let r = h.refresher(dir.path(), 2);
        let err = r.refresh().await.unwrap_err();
        assert_eq!(err, RefreshError::CatalogUnreachable);
        let line = err.log_line();
        assert!(line.contains("retrying next interval"), "{line}");
        // No line names a URL, a host or a query.
        for e in [
            RefreshError::CatalogUnreachable,
            RefreshError::CatalogSignature,
            RefreshError::CatalogInvalid,
            RefreshError::CatalogOlder,
            RefreshError::ManifestUnreachable("georgia".into()),
            RefreshError::ManifestSignature("georgia".into()),
            RefreshError::ManifestInvalid("georgia".into()),
            RefreshError::ListUnreachable("georgia".into()),
            RefreshError::ListHash("georgia".into()),
            RefreshError::Index,
            RefreshError::Disk,
        ] {
            let l = e.log_line();
            assert!(!l.contains("://") && !l.contains('?') && !l.contains("127.0.0.1") && !l.contains('/'), "{l}");
        }
        // The next interval's refresh works once the host is back.
        h.version("georgia", "2026-12-02", "2026-12-02T04:00:00Z", &[K1]);
        h.catalog("2026-12-02T05:00:00Z", &[("georgia", "2026-12-02")]);
        assert!(r.refresh().await.unwrap().0.by_key(key(K1)).is_some());
    }

    #[tokio::test]
    async fn files_written_only_under_dir() {
        let h = host().await;
        let root = tempfile::tempdir().unwrap();
        let dir = root.path().join("packs");
        let r = h.refresher(&dir, 2);
        // Ids and versions that would climb out of the folder are refused, whatever the catalog says.
        h.version("georgia", "2026-12-02", "2026-12-02T04:00:00Z", &[K1]);
        for bad in ["../../x", "2026-12-02/../../x", "..", "2026-12-02-abc"] {
            h.catalog("2026-12-02T05:00:00Z", &[("georgia", bad)]);
            assert_eq!(r.refresh().await.err(), Some(RefreshError::ManifestInvalid("georgia".into())), "{bad}");
        }
        h.catalog("2026-12-02T05:00:00Z", &[("georgia", "2026-12-02"), ("other", "2026-12-02")]);
        r.refresh().await.unwrap();
        // Everything written is under dir; packs not configured are never fetched.
        let mut all = Vec::new();
        fn walk(p: &Path, out: &mut Vec<PathBuf>) {
            for e in std::fs::read_dir(p).unwrap().flatten() {
                if e.path().is_dir() {
                    walk(&e.path(), out);
                }
                out.push(e.path());
            }
        }
        walk(root.path(), &mut all);
        assert!(all.iter().all(|p| p.starts_with(&dir)), "{all:?}");
        let names: Vec<String> = all.iter().map(|p| p.strip_prefix(&dir).unwrap().to_string_lossy().into_owned()).collect();
        let mut names: Vec<String> = names.into_iter().filter(|n| !n.is_empty()).collect();
        names.sort();
        assert_eq!(names, ["catalog-seen.txt", "georgia", "georgia/2026-12-02", "georgia/2026-12-02/built_at", "georgia/2026-12-02/segments.csv"]);
        assert!(h.asked.lock().unwrap().iter().all(|p| !p.contains("pack-other")));
    }

    #[test]
    fn version_and_time_shapes() {
        for ok in ["2027-01-02", "2027-01-02-2", "2027-01-02-12"] {
            assert!(is_version(ok), "{ok}");
        }
        for bad in ["", "2027-1-02", "2027-01-02-", "2027-01-02-x", "../2027-01", "2027-01-02/..", "2027-01-02-12345"] {
            assert!(!is_version(bad), "{bad}");
        }
        assert!(is_utc_time("2027-01-02T05:00:00Z"));
        assert!(!is_utc_time("2027-01-02 05:00:00Z") && !is_utc_time("2027-01-02T05:00:00+00:00"));
    }

    /// The ordering vectors shared with the app and the pipeline (final review Minor 2). The hub orders kept versions
    /// by `built_at` and catalogs by `updated`, both as strings, which is right only for the one time form.
    #[test]
    fn shared_order_vectors() {
        let raw = include_str!(concat!(env!("CARGO_MANIFEST_DIR"), "/../packs/schema/order-vectors.json"));
        let v: serde_json::Value = serde_json::from_str(raw).unwrap();
        for t in v["times_valid"].as_array().unwrap() {
            assert!(is_utc_time(t.as_str().unwrap()), "{t}");
        }
        for t in v["times_invalid"].as_array().unwrap() {
            assert!(!is_utc_time(t.as_str().unwrap()), "{t}");
        }
        for pair in v["versions"].as_array().unwrap() {
            for side in ["a", "b"] {
                assert!(is_version(pair[side].as_str().unwrap()), "{pair}");
            }
        }
    }
}
