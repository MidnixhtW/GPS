//! Valhalla's live-traffic file (`traffic.tar`), memory-mapped and modified
//! in place. Valhalla maps the same file and reads it as volatile memory, so
//! aligned 8-byte stores become visible to the router without a restart. The
//! file is never truncated, resized, replaced or renamed here.

use super::{EdgeRef, SegmentIndex};
use anyhow::{bail, ensure, Context};
use memmap2::MmapMut;
use std::collections::HashMap;
use std::fs::OpenOptions;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

/// `traffic_tile_version` Valhalla 3.x requires in every tile header.
pub const TRAFFIC_TILE_VERSION: u32 = 3;
const BLOCK: usize = 512;
const TILE_HEADER: usize = 32;
const INDEX_ENTRY: usize = 16; // <QLL: data offset u64, tile id u32, size u32

/// Encode a speed as a Valhalla `TrafficSpeed` word: overall speed and
/// speed1 = round(km/h / 2) with km/h clamped to [2, 252], breakpoint1 = 255
/// (one subsegment covering the whole edge), congestion unknown. Never 0,
/// because an overall speed of 0 means the road is closed.
pub fn encode_speed(kmh: f64) -> u64 {
    let kmh = if kmh.is_nan() {
        2.0
    } else {
        kmh.clamp(2.0, 252.0)
    };
    let e = (kmh / 2.0).round() as u64; // f64::round: half away from zero
    e | e << 7 | 255 << 28
}

#[derive(Clone, Copy, Debug)]
struct Tile {
    offset: usize,
    edges: u32,
}

pub struct TrafficFile {
    map: MmapMut,
    tiles: HashMap<u32, Tile>,
}

fn u32_at(b: &[u8], at: usize) -> u32 {
    u32::from_le_bytes(b[at..at + 4].try_into().unwrap())
}

fn u64_at(b: &[u8], at: usize) -> u64 {
    u64::from_le_bytes(b[at..at + 8].try_into().unwrap())
}

fn octal(field: &[u8]) -> anyhow::Result<usize> {
    let s = std::str::from_utf8(field)?.trim_matches(|c: char| c == '\0' || c == ' ');
    Ok(usize::from_str_radix(s, 8)?)
}

impl TrafficFile {
    pub fn open(path: &Path) -> anyhow::Result<Self> {
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .open(path)
            .with_context(|| format!("opening traffic file {}", path.display()))?;
        // SAFETY: the file is shared with Valhalla, which only reads it; all
        // our stores to tile data are aligned 8-byte atomic stores.
        let map = unsafe { MmapMut::map_mut(&file) }
            .with_context(|| format!("mapping traffic file {}", path.display()))?;
        let tiles = Self::parse_index(&map)?;
        Ok(Self { map, tiles })
    }

    fn parse_index(b: &[u8]) -> anyhow::Result<HashMap<u32, Tile>> {
        ensure!(b.len() >= BLOCK, "traffic file too short");
        let name_end = b[..100].iter().position(|&c| c == 0).unwrap_or(100);
        ensure!(
            &b[..name_end] == b"index.bin",
            "first tar member must be index.bin"
        );
        let size = octal(&b[124..136]).context("bad index.bin size")?;
        ensure!(
            size.is_multiple_of(INDEX_ENTRY),
            "index.bin size is not a whole number of entries"
        );
        ensure!(
            BLOCK + size <= b.len(),
            "index.bin runs past the end of the file"
        );
        let mut tiles = HashMap::new();
        for at in (BLOCK..BLOCK + size).step_by(INDEX_ENTRY) {
            let offset = usize::try_from(u64_at(b, at))?;
            let tile_id = u32_at(b, at + 8);
            let len = u32_at(b, at + 12) as usize;
            ensure!(
                offset.is_multiple_of(8),
                "tile {tile_id}: data offset not 8-byte aligned"
            );
            ensure!(
                len >= TILE_HEADER && offset.checked_add(len).is_some_and(|end| end <= b.len()),
                "tile {tile_id}: data runs past the end of the file"
            );
            let edges = u32_at(b, offset + 16);
            let version = u32_at(b, offset + 20);
            ensure!(
                version == TRAFFIC_TILE_VERSION,
                "tile {tile_id}: traffic_tile_version {version}, expected {TRAFFIC_TILE_VERSION}"
            );
            ensure!(
                len == TILE_HEADER + 8 * edges as usize,
                "tile {tile_id}: size {len} does not match {edges} edges"
            );
            if tiles.insert(tile_id, Tile { offset, edges }).is_some() {
                bail!("tile {tile_id} listed twice in index.bin");
            }
        }
        Ok(tiles)
    }

    /// Check that every edge of the bundle's own build in the segment index exists in this file (pack segments have
    /// no edge here).
    pub fn validate(&self, index: &SegmentIndex) -> anyhow::Result<()> {
        for (seg, info) in index.iter() {
            let Some(e) = info.edge else { continue };
            let name = match info.legacy {
                Some(l) => format!("{}/{}", l.way_id, l.index),
                None => format!("{seg:?}"),
            };
            let tile = self
                .tiles
                .get(&e.tile_id)
                .with_context(|| format!("segment {name}: tile {} missing", e.tile_id))?;
            ensure!(
                e.local < tile.edges,
                "segment {name}: edge {} out of range for tile {} ({} edges)",
                e.local,
                e.tile_id,
                tile.edges
            );
        }
        Ok(())
    }

    fn slot(&self, e: EdgeRef) -> Option<usize> {
        let tile = self.tiles.get(&e.tile_id)?;
        (e.local < tile.edges).then(|| tile.offset + TILE_HEADER + 8 * e.local as usize)
    }

    fn check(&self, at: usize) {
        assert!(at.is_multiple_of(8) && at + 8 <= self.map.len());
    }

    /// Store one 8-byte word as an atomic: unlike a volatile write, an atomic
    /// store is guaranteed untorn, which Valhalla relies on when it reads a
    /// speed word while we write it.
    fn store(&mut self, at: usize, word: u64) {
        self.check(at);
        // SAFETY: in bounds and 8-byte aligned (checked above; the mapping
        // itself is page-aligned), derived from the mutable mapping, and the
        // atomic does not outlive this call. The other process (Valhalla)
        // only reads the shared memory.
        let slot = unsafe { AtomicU64::from_ptr(self.map.as_mut_ptr().add(at).cast::<u64>()) };
        slot.store(word.to_le(), Ordering::Relaxed);
    }

    fn load(&self, at: usize) -> u64 {
        self.check(at);
        // SAFETY: as in `store`; a read only (used by tests and diagnostics).
        u64::from_le(unsafe { std::ptr::read_volatile(self.map.as_ptr().add(at).cast::<u64>()) })
    }

    /// Zero every speed slot (unknown speed) in every tile.
    pub fn clear_all(&mut self) {
        let tiles: Vec<Tile> = self.tiles.values().copied().collect();
        for t in tiles {
            for i in 0..t.edges as usize {
                self.store(t.offset + TILE_HEADER + 8 * i, 0);
            }
        }
    }

    /// Write one edge's speed word. Edges not in the file are ignored
    /// (`validate` rules them out before a writer is created).
    pub fn set(&mut self, e: EdgeRef, word: u64) {
        if let Some(at) = self.slot(e) {
            self.store(at, word);
        }
    }

    /// Record the time of the latest write in a tile's header.
    pub fn touch(&mut self, tile_id: u32, unix_secs: u64) {
        if let Some(t) = self.tiles.get(&tile_id).copied() {
            self.store(t.offset + 8, unix_secs);
        }
    }

    /// Start writing dirty pages back to the file (Valhalla sees the
    /// mapping straight away; this only bounds what a crash can lose).
    pub fn flush(&self) -> std::io::Result<()> {
        self.map.flush_async()
    }

    /// Write dirty pages back and wait for it (used when stopping).
    pub fn flush_sync(&self) -> std::io::Result<()> {
        self.map.flush()
    }

    /// Current word for an edge (0 when unset or not in the file).
    pub fn get(&self, e: EdgeRef) -> u64 {
        self.slot(e).map_or(0, |at| self.load(at))
    }
}

/// Reopen a traffic file and zero every speed slot, so Valhalla stops
/// routing on speeds nobody is updating any more.
pub fn clear_file(path: &Path) -> anyhow::Result<()> {
    let mut f = TrafficFile::open(path)?;
    f.clear_all();
    f.flush_sync().context("flushing traffic file")
}

/// Test support: synthetic traffic files (used by unit and API tests).
#[doc(hidden)]
pub mod testing {
    use super::{BLOCK, INDEX_ENTRY, TILE_HEADER, TRAFFIC_TILE_VERSION};

    fn tar_header(name: &str, size: usize) -> [u8; BLOCK] {
        let mut h = [0u8; BLOCK];
        h[..name.len()].copy_from_slice(name.as_bytes());
        h[100..108].copy_from_slice(b"0000644\0");
        h[108..116].copy_from_slice(b"0000000\0");
        h[116..124].copy_from_slice(b"0000000\0");
        h[124..136].copy_from_slice(format!("{size:011o}\0").as_bytes());
        h[136..148].copy_from_slice(b"00000000000\0");
        h[148..156].copy_from_slice(b"        ");
        h[156] = b'0';
        h[257..263].copy_from_slice(b"ustar\0");
        h[263..265].copy_from_slice(b"00");
        let sum: u32 = h.iter().map(|&c| u32::from(c)).sum();
        h[148..156].copy_from_slice(format!("{sum:06o}\0 ").as_bytes());
        h
    }

    fn pad(buf: &mut Vec<u8>) {
        buf.resize(buf.len().div_ceil(BLOCK) * BLOCK, 0);
    }

    /// A ustar archive laid out like `valhalla_build_extract --with-traffic`,
    /// with `edges` empty speed slots in each `(tile_id, edges)` tile.
    pub fn synthetic_tar_bytes(tiles: &[(u32, u32)]) -> Vec<u8> {
        let index_size = INDEX_ENTRY * tiles.len();
        let mut offset = BLOCK + index_size.div_ceil(BLOCK) * BLOCK;
        let mut index = Vec::new();
        let mut members = Vec::new();
        for &(tile_id, edges) in tiles {
            let size = TILE_HEADER + 8 * edges as usize;
            let data_offset = offset + BLOCK;
            index.extend_from_slice(&(data_offset as u64).to_le_bytes());
            index.extend_from_slice(&tile_id.to_le_bytes());
            index.extend_from_slice(&(size as u32).to_le_bytes());
            let level = tile_id & 7;
            let id = tile_id >> 3;
            let mut m = tar_header(
                &format!("{level}/{:03}/{:03}.gph", id / 1000, id % 1000),
                size,
            )
            .to_vec();
            m.extend_from_slice(&u64::from(tile_id).to_le_bytes());
            m.extend_from_slice(&0u64.to_le_bytes());
            for v in [edges, TRAFFIC_TILE_VERSION, 0, 0] {
                m.extend_from_slice(&v.to_le_bytes());
            }
            m.resize(BLOCK + size, 0);
            pad(&mut m);
            offset += m.len();
            members.push(m);
        }
        let mut buf = tar_header("index.bin", index_size).to_vec();
        buf.extend_from_slice(&index);
        pad(&mut buf);
        for m in members {
            buf.extend_from_slice(&m);
        }
        buf.extend_from_slice(&[0u8; 2 * BLOCK]);
        buf
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::testing::synthetic_tar_bytes;
    use super::*;
    use crate::traffic::TEST_CSV as CSV;
    use std::io::Write;

    pub(crate) fn synthetic_tar(tiles: &[(u32, u32)]) -> tempfile::NamedTempFile {
        let mut f = tempfile::NamedTempFile::new().unwrap();
        f.write_all(&synthetic_tar_bytes(tiles)).unwrap();
        f.flush().unwrap();
        f
    }

    fn ix() -> SegmentIndex {
        SegmentIndex::parse(CSV).unwrap()
    }

    #[test]
    fn encodes_speeds() {
        assert_eq!(encode_speed(40.0), 68_451_043_860);
        assert_eq!(encode_speed(0.4), 68_451_041_409); // clamped to 2 km/h, never 0 (closed)
        assert_eq!(encode_speed(300.0), 68_451_057_534); // clamped to 252
        assert_eq!(encode_speed(5.0) & 0x7F, 3); // 2.5 rounds half away from zero
    }

    #[test]
    fn opens_and_validates() {
        let f = synthetic_tar(&[(21784, 12)]);
        let t = TrafficFile::open(f.path()).unwrap();
        t.validate(&ix()).unwrap();
        let small = synthetic_tar(&[(21784, 4)]); // local 11 out of range
        assert!(TrafficFile::open(small.path())
            .unwrap()
            .validate(&ix())
            .is_err());
        let other = synthetic_tar(&[(99, 12)]); // tile missing
        assert!(TrafficFile::open(other.path())
            .unwrap()
            .validate(&ix())
            .is_err());
    }

    #[test]
    fn rejects_wrong_version() {
        let f = synthetic_tar(&[(21784, 12)]);
        let mut bytes = std::fs::read(f.path()).unwrap();
        let data = u64_at(&bytes, BLOCK) as usize;
        bytes[data + 20..data + 24].copy_from_slice(&2u32.to_le_bytes());
        std::fs::write(f.path(), &bytes).unwrap();
        let err = TrafficFile::open(f.path()).err().unwrap().to_string();
        assert!(err.contains("traffic_tile_version"), "{err}");
    }

    #[test]
    fn rejects_truncated_file() {
        let f = synthetic_tar(&[(21784, 12)]);
        let bytes = std::fs::read(f.path()).unwrap();
        std::fs::write(f.path(), &bytes[..BLOCK * 2 + 40]).unwrap();
        assert!(TrafficFile::open(f.path()).is_err());
    }

    #[test]
    fn clear_file_zeroes_every_slot() {
        let f = synthetic_tar(&[(21784, 12), (99, 3)]);
        let e = EdgeRef {
            tile_id: 99,
            local: 2,
        };
        {
            let mut t = TrafficFile::open(f.path()).unwrap();
            t.set(e, 7);
            t.flush_sync().unwrap();
        }
        clear_file(f.path()).unwrap();
        assert_eq!(TrafficFile::open(f.path()).unwrap().get(e), 0);
        assert!(clear_file(Path::new("/nonexistent/traffic.tar")).is_err());
    }

    #[test]
    fn set_get_touch_round_trip() {
        let f = synthetic_tar(&[(21784, 12), (99, 3)]);
        let len = std::fs::metadata(f.path()).unwrap().len();
        {
            let mut t = TrafficFile::open(f.path()).unwrap();
            let e = EdgeRef {
                tile_id: 99,
                local: 2,
            };
            t.set(e, 7);
            t.touch(99, 1_797_000_000);
            t.set(
                EdgeRef {
                    tile_id: 99,
                    local: 3,
                },
                9,
            ); // out of range: ignored
            assert_eq!(t.get(e), 7);
            t.flush().unwrap();
        }
        let bytes = std::fs::read(f.path()).unwrap();
        assert_eq!(bytes.len() as u64, len, "file size never changes");
        let t = TrafficFile::open(f.path()).unwrap();
        let off = t.tiles[&99].offset;
        assert_eq!(u64_at(&bytes, off + 8), 1_797_000_000);
        assert_eq!(
            t.get(EdgeRef {
                tile_id: 99,
                local: 2
            }),
            7
        );
    }
}
