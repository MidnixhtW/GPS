//! Segment index: maps the segments phones report speeds on (by stable key, or by an old app's `(way_id, index)`)
//! to their road class, zoom-12 tile and, for the bundle's own build, the Valhalla directed edge.

pub mod file;
pub mod writer;

use crate::config::TrafficConfig;
pub use crate::speeds::{SegRef, SegmentKey};
use crate::speeds::SegmentId;
use anyhow::{bail, Context};
use std::collections::HashMap;
use std::path::Path;
use std::sync::Arc;

/// Valhalla road classes, as the segment index names them.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RoadClass {
    Motorway,
    Trunk,
    Primary,
    Secondary,
    Tertiary,
    Unclassified,
    Residential,
    ServiceOther,
}

impl RoadClass {
    pub fn from_valhalla(s: &str) -> Option<Self> {
        Some(match s {
            "motorway" => Self::Motorway,
            "trunk" => Self::Trunk,
            "primary" => Self::Primary,
            "secondary" => Self::Secondary,
            "tertiary" => Self::Tertiary,
            "unclassified" => Self::Unclassified,
            "residential" => Self::Residential,
            "service_other" => Self::ServiceOther,
            _ => return None,
        })
    }

    /// Highest speed (km/h) a report on this class of road may carry.
    pub fn max_kmh(self) -> f64 {
        match self {
            Self::Motorway => 200.0,
            Self::Trunk => 180.0,
            Self::Primary => 160.0,
            Self::Secondary => 140.0,
            Self::Tertiary => 120.0,
            Self::Unclassified => 100.0,
            Self::Residential => 80.0,
            Self::ServiceOther => 60.0,
        }
    }
}

/// A directed edge: its tile (base GraphId value, as in `traffic.tar`'s
/// `index.bin`) and its local id within that tile.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct EdgeRef {
    pub tile_id: u32,
    pub local: u32,
}

/// Split a Valhalla GraphId value (level 3 bits, tile 22 bits, id 21 bits).
pub fn edge_ref(graph_id: u64) -> EdgeRef {
    let level = graph_id & 0x7;
    let tile = (graph_id >> 3) & 0x3F_FFFF;
    let local = (graph_id >> 25) & 0x1F_FFFF;
    EdgeRef {
        tile_id: (tile << 3 | level) as u32,
        local: local as u32,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SegmentInfo {
    /// The Valhalla edge in the hub's own `traffic.tar`: set only for segments of the bundle's own build. A pack's
    /// edge ids belong to the pack's tiles, which this hub's router doesn't use.
    pub edge: Option<EdgeRef>,
    pub class: RoadClass,
    pub tile_x: u32,
    pub tile_y: u32,
    /// `(way_id, index)` in the bundle's own build, for old apps; None for segments known only from pack lists.
    pub legacy: Option<SegmentId>,
}

/// The segment index: the bundle's own `segments.csv` (with its `(way_id, index)` legacy map) and/or the segment
/// lists of one or more pack versions, keyed by stable segment key (spec §6.4). The same key in several files is one
/// segment, so reports from phones on different pack versions count together.
///
/// Stored as sorted arrays, not hash maps, so a Georgia-size list (~1M rows) costs about 34 bytes a row: the rows in
/// tile order (`refs`, `rows`; a tile's segments are one slice), a key-order permutation for lookups, and, only for
/// the bundle's own build, its edges and legacy ids (review I4; measured in tests/index_memory.rs).
#[derive(Debug)]
pub struct SegmentIndex {
    /// The bundle's own build version, else the first file's.
    pub version: String,
    versions: Vec<String>,
    /// Every segment, sorted by (tile, ref).
    refs: Vec<SegRef>,
    /// Same order as `refs`.
    rows: Vec<Compact>,
    /// Row numbers sorted by ref.
    order: Vec<u32>,
    /// A tile's slice of `refs`: (start, len).
    tiles: HashMap<(u16, u16), (u32, u32)>,
    /// The bundle's own rows: (row, edge, legacy id), sorted by row.
    own: Vec<(u32, EdgeRef, SegmentId)>,
    /// The bundle's own `(way_id, index)` → row, sorted by id.
    legacy: Vec<(SegmentId, u32)>,
}

#[derive(Clone, Copy, Debug)]
struct Compact {
    tile_x: u16,
    tile_y: u16,
    class: RoadClass,
}

const HEADER: &str = "way_id,index,edge_id,road_class,tile_x,tile_y";
/// v2 builds add the stable segment key (spec §7.2) as a seventh column.
const HEADER_WITH_KEY: &str = "way_id,index,edge_id,road_class,tile_x,tile_y,key";

/// A row while an index is being built.
struct Staged {
    r: SegRef,
    file: u8,
    tile: (u16, u16),
    class: RoadClass,
}

/// Collects the rows of every file, then sorts them into a [`SegmentIndex`].
struct Builder {
    versions: Vec<String>,
    rows: Vec<Staged>,
    own: Vec<(SegRef, EdgeRef, SegmentId)>,
}

impl Builder {
    fn new(none: bool) -> anyhow::Result<Self> {
        if none {
            bail!("no segment index file");
        }
        Ok(Self { versions: Vec::new(), rows: Vec::new(), own: Vec::new() })
    }

    fn add(&mut self, r: impl std::io::BufRead, own: bool, size_hint: u64) -> anyhow::Result<()> {
        let file = u8::try_from(self.versions.len()).context("too many segment lists")?;
        // About 60 bytes of text a row: reserve once rather than doubling past the need.
        self.rows.reserve((size_hint / 55) as usize);
        let version = parse_rows(r, own, |line_no, row| {
            let Row { seg, edge, class, tile_x, tile_y, key } = row;
            let tile = (
                u16::try_from(tile_x).ok().filter(|&x| x < 4096),
                u16::try_from(tile_y).ok().filter(|&y| y < 4096),
            );
            let (Some(x), Some(y)) = tile else { bail!("line {line_no}: not a zoom-12 tile") };
            // A row without a key (an old bundle build) is known only by its (way_id, index).
            let r = key.map_or(SegRef::Legacy(seg), SegRef::Key);
            self.rows.push(Staged { r, file, tile: (x, y), class });
            if own {
                self.own.push((r, edge, seg));
            }
            Ok(())
        })?;
        self.versions.push(version);
        Ok(())
    }

    fn finish(self) -> anyhow::Result<SegmentIndex> {
        let Self { versions, mut rows, own } = self;
        // By ref, then file: the first file's row for a shared key is kept (the own build's edges and ids win).
        rows.sort_unstable_by_key(|s| (s.r, s.file));
        for w in rows.windows(2) {
            if w[0].r == w[1].r && w[0].file == w[1].file {
                match w[0].r {
                    SegRef::Key(k) => bail!("duplicate key {} in segment list {}", k.hex(), versions[w[0].file as usize]),
                    SegRef::Legacy(id) => bail!("duplicate segment {}/{}", id.way_id, id.index),
                }
            }
        }
        rows.dedup_by_key(|s| s.r);
        rows.sort_unstable_by_key(|s| (s.tile, s.r));
        rows.shrink_to_fit();
        let n = rows.len();
        let mut refs = Vec::with_capacity(n);
        let mut compact = Vec::with_capacity(n);
        let mut tiles: HashMap<(u16, u16), (u32, u32)> = HashMap::new();
        for (i, s) in rows.into_iter().enumerate() {
            refs.push(s.r);
            compact.push(Compact { tile_x: s.tile.0, tile_y: s.tile.1, class: s.class });
            tiles.entry(s.tile).or_insert((i as u32, 0)).1 += 1;
        }
        let mut order: Vec<u32> = (0..n as u32).collect();
        order.sort_unstable_by_key(|&i| refs[i as usize]);
        let mut ix = SegmentIndex {
            version: versions[0].clone(),
            versions,
            refs,
            rows: compact,
            order,
            tiles,
            own: Vec::new(),
            legacy: Vec::new(),
        };
        let mut own_rows: Vec<(u32, EdgeRef, SegmentId)> = Vec::with_capacity(own.len());
        let mut legacy = Vec::with_capacity(own.len());
        for (r, edge, seg) in own {
            let row = ix.row_of(r).expect("own row is in the index");
            own_rows.push((row, edge, seg));
            legacy.push((seg, row));
        }
        own_rows.sort_unstable_by_key(|o| o.0);
        legacy.sort_unstable_by_key(|l| l.0);
        if let Some(w) = legacy.windows(2).find(|w| w[0].0 == w[1].0) {
            bail!("duplicate segment {}/{}", w[0].0.way_id, w[0].0.index);
        }
        ix.own = own_rows;
        ix.legacy = legacy;
        Ok(ix)
    }
}

impl SegmentIndex {
    /// The bundle's own index only.
    pub fn load(path: &Path) -> anyhow::Result<Self> {
        Self::load_many(Some(path), &[])
    }

    /// The bundle's own index (`own`: legacy map, edges for the writer) and pack segment lists (keys only), loaded
    /// as their union. At least one file is needed. Each file is streamed, one at a time: no list's text is ever held
    /// whole (review I4; see tests/index_memory.rs).
    pub fn load_many(own: Option<&Path>, packs: &[std::path::PathBuf]) -> anyhow::Result<Self> {
        let mut b = Builder::new(own.is_none() && packs.is_empty())?;
        let open = |p: &Path| -> anyhow::Result<(std::io::BufReader<std::fs::File>, u64)> {
            let f = std::fs::File::open(p).with_context(|| format!("reading segment index {}", p.display()))?;
            let len = f.metadata().map(|m| m.len()).unwrap_or(0);
            Ok((std::io::BufReader::new(f), len))
        };
        for (p, is_own) in own.into_iter().map(|p| (p, true)).chain(packs.iter().map(|p| (p.as_path(), false))) {
            let (r, len) = open(p)?;
            b.add(r, is_own, len).with_context(|| format!("parsing segment index {}", p.display()))?;
        }
        b.finish().context("building segment index")
    }

    /// The bundle's own index from text.
    pub fn parse(text: &str) -> anyhow::Result<Self> {
        Self::parse_many(Some(text), &[])
    }

    /// See [`Self::load_many`]. The own file is read first, so its edges and legacy ids win for a shared key.
    pub fn parse_many(own: Option<&str>, packs: &[&str]) -> anyhow::Result<Self> {
        let mut b = Builder::new(own.is_none() && packs.is_empty())?;
        if let Some(text) = own {
            b.add(text.as_bytes(), true, text.len() as u64).context("bundle segment index")?;
        }
        for (i, text) in packs.iter().enumerate() {
            b.add(text.as_bytes(), false, text.len() as u64).with_context(|| format!("pack segment list {}", i + 1))?;
        }
        b.finish()
    }

    /// Checks a downloaded pack segment list the way [`Self::load_many`] would read it (header, every row, no
    /// duplicate key) without building an index: it keeps only the keys seen, about 20 MB for Georgia.
    pub fn validate_list(r: impl std::io::Read) -> anyhow::Result<()> {
        let mut seen = std::collections::HashSet::new();
        parse_rows(std::io::BufReader::new(r), false, |line_no, row| {
            let k = row.key.expect("pack rows have keys");
            if row.tile_x >= 4096 || row.tile_y >= 4096 {
                bail!("line {line_no}: not a zoom-12 tile");
            }
            if !seen.insert(k) {
                bail!("line {line_no}: duplicate key {}", k.hex());
            }
            Ok(())
        })
        .map(drop)
    }

    fn row_of(&self, r: SegRef) -> Option<u32> {
        self.order.binary_search_by(|&i| self.refs[i as usize].cmp(&r)).ok().map(|k| self.order[k])
    }

    fn info(&self, row: u32) -> SegmentInfo {
        let c = self.rows[row as usize];
        let own = self.own.binary_search_by_key(&row, |o| o.0).ok().map(|k| self.own[k]);
        SegmentInfo {
            edge: own.map(|o| o.1),
            class: c.class,
            tile_x: u32::from(c.tile_x),
            tile_y: u32::from(c.tile_y),
            legacy: own.map(|o| o.2),
        }
    }

    /// Every file's version, the bundle's own first, then the packs' in the order given.
    pub fn versions(&self) -> &[String] {
        &self.versions
    }

    pub fn get(&self, r: SegRef) -> Option<SegmentInfo> {
        self.row_of(r).map(|row| self.info(row))
    }

    /// The segment a v2 item names by key.
    pub fn by_key(&self, k: SegmentKey) -> Option<(SegRef, SegmentInfo)> {
        let r = SegRef::Key(k);
        self.get(r).map(|i| (r, i))
    }

    /// The segment an old app names by `(way_id, index)`: only the bundle's own build has these.
    pub fn by_legacy(&self, id: SegmentId) -> Option<(SegRef, SegmentInfo)> {
        let k = self.legacy.binary_search_by_key(&id, |l| l.0).ok()?;
        let row = self.legacy[k].1;
        Some((self.refs[row as usize], self.info(row)))
    }

    pub fn len(&self) -> usize {
        self.refs.len()
    }

    pub fn is_empty(&self) -> bool {
        self.refs.is_empty()
    }

    pub fn iter(&self) -> impl Iterator<Item = (SegRef, SegmentInfo)> + '_ {
        (0..self.refs.len() as u32).map(|row| (self.refs[row as usize], self.info(row)))
    }

    /// Segments whose midpoint lies in zoom-12 tile `x/y` (borrowed from the index, never copied).
    pub fn in_tile(&self, x: u32, y: u32) -> &[SegRef] {
        let (Ok(x), Ok(y)) = (u16::try_from(x), u16::try_from(y)) else { return &[] };
        self.tiles.get(&(x, y)).map_or(&[], |&(start, len)| &self.refs[start as usize..(start + len) as usize])
    }
}

/// One row of a segment list.
struct Row {
    seg: SegmentId,
    edge: EdgeRef,
    class: RoadClass,
    tile_x: u32,
    tile_y: u32,
    key: Option<SegmentKey>,
}

/// Streams a segment list line by line (one reused buffer): checks the version line and header, then calls [row] for
/// each row. Returns the version.
fn parse_rows(
    mut r: impl std::io::BufRead,
    own: bool,
    mut row: impl FnMut(usize, Row) -> anyhow::Result<()>,
) -> anyhow::Result<String> {
    let mut line = String::new();
    let mut next = |line: &mut String| -> anyhow::Result<bool> {
        line.clear();
        Ok(r.read_line(line).context("reading segment list")? > 0)
    };
    next(&mut line)?;
    let version = line
        .trim_end_matches(['\n', '\r'])
        .strip_prefix("# version=")
        .map(str::trim)
        .filter(|v| !v.is_empty())
        .context("first line must be \"# version=<version>\"")?
        .to_string();
    next(&mut line)?;
    let fields = match line.trim() {
        HEADER if own => 6,
        HEADER => bail!("a pack segment list needs the key column ({HEADER_WITH_KEY:?})"),
        HEADER_WITH_KEY => 7,
        _ => bail!("second line must be the header {HEADER:?} or {HEADER_WITH_KEY:?}"),
    };
    let mut line_no = 2;
    while next(&mut line)? {
        line_no += 1;
        if line.trim().is_empty() {
            continue;
        }
        let mut f = [""; 7];
        let mut n = 0;
        for part in line.trim_end_matches(['\n', '\r']).split(',') {
            if n == fields {
                bail!("line {line_no}: expected {fields} fields");
            }
            f[n] = part.trim();
            n += 1;
        }
        if n != fields {
            bail!("line {line_no}: expected {fields} fields");
        }
        let num = |i: usize, name: &str| -> anyhow::Result<u64> {
            f[i].parse::<u64>().with_context(|| format!("line {line_no}: bad {name} {:?}", f[i]))
        };
        let small = |i: usize, name: &str| -> anyhow::Result<u32> {
            u32::try_from(num(i, name)?).with_context(|| format!("line {line_no}: {name} out of range"))
        };
        let seg = SegmentId { way_id: num(0, "way_id")?, index: small(1, "index")? };
        let edge = edge_ref(num(2, "edge_id")?);
        let class = RoadClass::from_valhalla(f[3])
            .with_context(|| format!("line {line_no}: unknown road class {:?}", f[3]))?;
        let (tile_x, tile_y) = (small(4, "tile_x")?, small(5, "tile_y")?);
        let key = if fields == 7 {
            Some(SegmentKey::parse(f[6]).with_context(|| format!("line {line_no}: bad key {:?}", f[6]))?)
        } else {
            None
        };
        row(line_no, Row { seg, edge, class, tile_x, tile_y, key })?;
    }
    Ok(version)
}

/// The segment index the API reads, swapped whole when the hub refreshes its pack segment lists (Task 39): a request
/// takes the current `Arc` and keeps using it, so a swap never shows half an index.
#[derive(Debug, Default)]
pub struct SharedIndex(std::sync::RwLock<Option<Arc<SegmentIndex>>>);

impl SharedIndex {
    pub fn new(index: Option<Arc<SegmentIndex>>) -> Self {
        Self(std::sync::RwLock::new(index))
    }

    pub fn current(&self) -> Option<Arc<SegmentIndex>> {
        self.0.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn set(&self, index: Option<Arc<SegmentIndex>>) {
        *self.0.write().unwrap_or_else(|e| e.into_inner()) = index;
    }
}

/// Why live-traffic writing is off although `[traffic]` is configured.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WriterOff {
    /// The traffic file is missing, unreadable or not writable.
    CannotOpen,
    /// The traffic file is not the one built with this segment index.
    Mismatch,
}

impl WriterOff {
    /// The one line the hub logs (no path: nothing in hub logs needs one).
    pub fn log_line(self) -> &'static str {
        match self {
            Self::CannotOpen => {
                "cannot open traffic file (missing, or not readable and writable by the hub); traffic writing disabled"
            }
            Self::Mismatch => {
                "traffic data does not match segment index; traffic writing disabled"
            }
        }
    }
}

/// The segment index and, when the traffic file matches it, the writer.
pub struct Loaded {
    pub index: Arc<SegmentIndex>,
    pub writer: Option<writer::TrafficWriter>,
    pub off: Option<WriterOff>,
}

/// Load the segment index (an error here stops startup: the operator asked
/// for it) and open the traffic file. A traffic file that cannot be opened
/// or does not match the index disables only the writer, is left untouched,
/// and is reported in one log line; the index still sets speed limits.
pub fn load(t: &TrafficConfig) -> anyhow::Result<Loaded> {
    let index = Arc::new(SegmentIndex::load(Path::new(&t.segments))?);
    let opened = file::TrafficFile::open(Path::new(&t.file));
    let result = match opened {
        Err(e) if e.downcast_ref::<std::io::Error>().is_some() => Err(WriterOff::CannotOpen),
        Err(_) => Err(WriterOff::Mismatch),
        Ok(f) => match f.validate(&index) {
            Ok(()) => Ok(f),
            Err(_) => Err(WriterOff::Mismatch),
        },
    };
    let (writer, off) = match result {
        Ok(f) => (Some(writer::TrafficWriter::new(f, index.clone())), None),
        Err(off) => {
            eprintln!("{}", off.log_line());
            (None, Some(off))
        }
    };
    Ok(Loaded { index, writer, off })
}

#[cfg(test)]
pub(crate) const TEST_CSV: &str = "# version=sample-202612140600\nway_id,index,edge_id,road_class,tile_x,tile_y\n100,0,33576216,primary,1087,1639\n100,1,100685080,primary,1087,1639\n102,0,369120536,motorway,1087,1639\n";

#[cfg(test)]
mod tests {
    use super::file::testing::synthetic_tar_bytes;
    use super::*;
    const CSV: &str = TEST_CSV;

    #[test]
    fn splits_graph_ids() {
        assert_eq!(
            edge_ref(33576216),
            EdgeRef {
                tile_id: 21784,
                local: 1
            }
        );
        assert_eq!(
            edge_ref(100685080),
            EdgeRef {
                tile_id: 21784,
                local: 3
            }
        );
        assert_eq!(
            edge_ref(369120536),
            EdgeRef {
                tile_id: 21784,
                local: 11
            }
        );
    }

    #[test]
    fn parses_index() {
        let ix = SegmentIndex::parse(CSV).unwrap();
        assert_eq!(ix.version, "sample-202612140600");
        assert_eq!(ix.len(), 3);
        let (_, s) = ix
            .by_legacy(SegmentId {
                way_id: 102,
                index: 0,
            })
            .unwrap();
        assert_eq!(s.class, RoadClass::Motorway);
        assert_eq!(s.edge.unwrap().local, 11);
        assert_eq!(ix.in_tile(1087, 1639).len(), 3);
        let tile: &[SegRef] = ix.in_tile(1087, 1639); // borrowed, not copied
        assert_eq!(tile.len(), 3);
        assert!(ix.in_tile(0, 0).is_empty());
    }

    #[test]
    fn parses_index_with_key_column() {
        let csv = "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n\
                   102,0,46913240506450,motorway,1087,1639,0123456789abcdef\n";
        let ix = SegmentIndex::parse(csv).unwrap();
        assert_eq!(ix.len(), 1);
        let k = SegmentKey::parse("0123456789abcdef").unwrap();
        let (r, info) = ix.by_key(k).unwrap();
        assert_eq!(r, SegRef::Key(k));
        assert_eq!(info.legacy, Some(SegmentId { way_id: 102, index: 0 }));
        assert_eq!(ix.by_legacy(SegmentId { way_id: 102, index: 0 }).unwrap().0, r);
        for bad in [
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n102,0,46913240506450,motorway,1087,1639\n",
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y\n102,0,46913240506450,motorway,1087,1639,0123456789abcdef\n",
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n102,0,1,motorway,1,1,0123456789ABCDEF\n",
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n102,0,1,motorway,1,1,0123\n",
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n1,0,1,motorway,1,1,0123456789abcdef\n2,0,2,motorway,1,1,0123456789abcdef\n",
        ] {
            assert!(SegmentIndex::parse(bad).is_err(), "{bad}");
        }
    }

    /// Old bundle builds (no key column) still load: their rows are legacy-only, known by `(way_id, index)`.
    #[test]
    fn csv_without_key_column_still_loads_legacy() {
        let ix = SegmentIndex::parse(CSV).unwrap();
        let id = SegmentId { way_id: 100, index: 1 };
        let (r, info) = ix.by_legacy(id).unwrap();
        assert_eq!(r, SegRef::Legacy(id));
        assert_eq!(info.legacy, Some(id));
        assert!(ix.iter().all(|(r, _)| matches!(r, SegRef::Legacy(_))));
        // A pack list must have keys.
        assert!(SegmentIndex::parse_many(None, &[CSV]).is_err());
    }

    #[test]
    fn pack_lists_have_no_legacy_map_and_no_edges() {
        let own = "# version=own\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n1,0,33576216,primary,1087,1639,00000000000000aa\n";
        let pack = "# version=p1\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n\
                    9,0,5,residential,7,7,00000000000000aa\n9,1,6,residential,7,7,00000000000000bb\n";
        let ix = SegmentIndex::parse_many(Some(own), &[pack]).unwrap();
        assert_eq!(ix.version, "own");
        assert_eq!(ix.versions(), ["own", "p1"]);
        // The shared key keeps the own build's row: its edge, class, tile and legacy id.
        let (_, aa) = ix.by_key(SegmentKey::parse("00000000000000aa").unwrap()).unwrap();
        assert_eq!((aa.class, aa.tile_x, aa.edge.map(|e| e.local)), (RoadClass::Primary, 1087, Some(1)));
        let (_, bb) = ix.by_key(SegmentKey::parse("00000000000000bb").unwrap()).unwrap();
        assert_eq!((bb.edge, bb.legacy), (None, None));
        assert!(ix.by_legacy(SegmentId { way_id: 9, index: 1 }).is_none());
        assert_eq!(ix.in_tile(7, 7).len(), 1);
        assert_eq!(ix.in_tile(1087, 1639).len(), 1);
        assert!(SegmentIndex::parse_many(None, &[]).is_err());
    }

    #[test]
    fn load_many_reads_files() {
        let dir = tempfile::tempdir().unwrap();
        let a = dir.path().join("a.csv");
        std::fs::write(&a, "# version=p1\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n9,0,5,residential,7,7,00000000000000bb\n").unwrap();
        let ix = SegmentIndex::load_many(None, &[a.clone()]).unwrap();
        assert_eq!(ix.len(), 1);
        assert!(SegmentIndex::load_many(None, &[dir.path().join("missing.csv")]).is_err());
    }

    #[test]
    fn rejects_bad_index() {
        for bad in [
            "way_id,index\n1,0\n",
            "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n1,0,5,spaceship,1,1\n",
            "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n1,0,notanumber,primary,1,1\n",
            "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n1,0,5,primary,1,1\n1,0,6,primary,1,1\n",
        ] {
            assert!(SegmentIndex::parse(bad).is_err(), "{bad}");
        }
    }

    fn traffic_config(dir: &Path, tar: &[u8]) -> TrafficConfig {
        let segments = dir.join("segments.csv");
        let file = dir.join("traffic.tar");
        std::fs::write(&segments, CSV).unwrap();
        if !tar.is_empty() {
            std::fs::write(&file, tar).unwrap();
        }
        TrafficConfig {
            segments: segments.to_string_lossy().into_owned(),
            file: file.to_string_lossy().into_owned(),
            interval_secs: 120,
        }
    }

    const EDGE: EdgeRef = EdgeRef {
        tile_id: 21784,
        local: 2,
    };

    #[test]
    fn load_keeps_index_when_file_does_not_match() {
        let dir = tempfile::tempdir().unwrap();
        // 4 edges: segment 102/0 (local 11) is out of range.
        let cfg = traffic_config(dir.path(), &synthetic_tar_bytes(&[(21784, 4)]));
        {
            let mut f = file::TrafficFile::open(Path::new(&cfg.file)).unwrap();
            f.set(EDGE, 77);
            f.flush_sync().unwrap();
        }
        let before = std::fs::read(&cfg.file).unwrap();
        let loaded = load(&cfg).unwrap();
        assert_eq!(loaded.index.len(), 3, "the index still sets class limits");
        assert!(loaded.writer.is_none());
        assert_eq!(loaded.off, Some(WriterOff::Mismatch));
        assert_eq!(
            std::fs::read(&cfg.file).unwrap(),
            before,
            "a file that does not match is never written"
        );
    }

    #[test]
    fn load_tells_a_missing_file_from_a_mismatch() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = traffic_config(dir.path(), &[]);
        let loaded = load(&cfg).unwrap();
        assert_eq!(loaded.index.len(), 3);
        assert!(loaded.writer.is_none());
        assert_eq!(loaded.off, Some(WriterOff::CannotOpen));
    }

    #[test]
    fn load_matching_file_starts_writer() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = traffic_config(dir.path(), &synthetic_tar_bytes(&[(21784, 12)]));
        let loaded = load(&cfg).unwrap();
        assert!(loaded.writer.is_some() && loaded.off.is_none());
    }

    #[test]
    fn load_without_index_is_an_error() {
        let dir = tempfile::tempdir().unwrap();
        let mut cfg = traffic_config(dir.path(), &synthetic_tar_bytes(&[(21784, 12)]));
        cfg.segments = dir.path().join("nope.csv").to_string_lossy().into_owned();
        assert!(load(&cfg).is_err());
    }

    #[test]
    fn writer_off_lines_are_distinct_and_name_no_path() {
        let (a, b) = (
            WriterOff::CannotOpen.log_line(),
            WriterOff::Mismatch.log_line(),
        );
        assert_ne!(a, b);
        for l in [a, b] {
            assert!(
                l.ends_with("traffic writing disabled") && !l.contains('/'),
                "{l}"
            );
        }
        assert!(b.contains("does not match"));
    }

    #[test]
    fn class_limits() {
        assert_eq!(RoadClass::Residential.max_kmh(), 80.0);
        assert_eq!(RoadClass::Motorway.max_kmh(), 200.0);
        assert_eq!(
            RoadClass::from_valhalla("service_other"),
            Some(RoadClass::ServiceOther)
        );
    }
}
