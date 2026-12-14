//! Segment index: maps the `(way_id, index)` segments phones report speeds on
//! to Valhalla directed edges, their road class and their zoom-12 tile.

pub mod file;
pub mod writer;

use crate::config::TrafficConfig;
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
    pub edge: EdgeRef,
    pub class: RoadClass,
    pub tile_x: u32,
    pub tile_y: u32,
}

/// The setup-built index (`segments.csv`) of every drivable directed edge.
#[derive(Debug)]
pub struct SegmentIndex {
    pub version: String,
    by_segment: HashMap<SegmentId, SegmentInfo>,
    by_tile: HashMap<(u32, u32), Vec<SegmentId>>,
}

const HEADER: &str = "way_id,index,edge_id,road_class,tile_x,tile_y";
/// v2 builds add the stable segment key (spec §7.2) as a seventh column; it is checked for shape but not used yet.
const HEADER_WITH_KEY: &str = "way_id,index,edge_id,road_class,tile_x,tile_y,key";

impl SegmentIndex {
    pub fn load(path: &Path) -> anyhow::Result<Self> {
        let text = std::fs::read_to_string(path)
            .with_context(|| format!("reading segment index {}", path.display()))?;
        Self::parse(&text).with_context(|| format!("parsing segment index {}", path.display()))
    }

    pub fn parse(text: &str) -> anyhow::Result<Self> {
        let mut lines = text.lines();
        let version = lines
            .next()
            .and_then(|l| l.strip_prefix("# version="))
            .map(str::trim)
            .filter(|v| !v.is_empty())
            .context("first line must be \"# version=<version>\"")?
            .to_string();
        let fields = match lines.next().map(str::trim) {
            Some(HEADER) => 6,
            Some(HEADER_WITH_KEY) => 7,
            _ => bail!("second line must be the header {HEADER:?} or {HEADER_WITH_KEY:?}"),
        };
        let mut by_segment = HashMap::new();
        let mut by_tile: HashMap<(u32, u32), Vec<SegmentId>> = HashMap::new();
        for (n, line) in lines.enumerate() {
            let line_no = n + 3;
            if line.trim().is_empty() {
                continue;
            }
            let f: Vec<&str> = line.split(',').map(str::trim).collect();
            if f.len() != fields {
                bail!("line {line_no}: expected {fields} fields");
            }
            let num = |i: usize, name: &str| -> anyhow::Result<u64> {
                f[i].parse::<u64>()
                    .with_context(|| format!("line {line_no}: bad {name} {:?}", f[i]))
            };
            let small = |i: usize, name: &str| -> anyhow::Result<u32> {
                u32::try_from(num(i, name)?)
                    .with_context(|| format!("line {line_no}: {name} out of range"))
            };
            let seg = SegmentId {
                way_id: num(0, "way_id")?,
                index: small(1, "index")?,
            };
            let edge = edge_ref(num(2, "edge_id")?);
            let class = RoadClass::from_valhalla(f[3])
                .with_context(|| format!("line {line_no}: unknown road class {:?}", f[3]))?;
            let (tile_x, tile_y) = (small(4, "tile_x")?, small(5, "tile_y")?);
            let info = SegmentInfo {
                edge,
                class,
                tile_x,
                tile_y,
            };
            if by_segment.insert(seg, info).is_some() {
                bail!(
                    "line {line_no}: duplicate segment {}/{}",
                    seg.way_id,
                    seg.index
                );
            }
            by_tile.entry((tile_x, tile_y)).or_default().push(seg);
        }
        Ok(Self {
            version,
            by_segment,
            by_tile,
        })
    }

    pub fn get(&self, s: SegmentId) -> Option<&SegmentInfo> {
        self.by_segment.get(&s)
    }

    pub fn len(&self) -> usize {
        self.by_segment.len()
    }

    pub fn is_empty(&self) -> bool {
        self.by_segment.is_empty()
    }

    pub fn iter(&self) -> impl Iterator<Item = (&SegmentId, &SegmentInfo)> {
        self.by_segment.iter()
    }

    /// Segments whose midpoint lies in zoom-12 tile `x/y` (borrowed from the
    /// per-tile index, never copied).
    pub fn in_tile(&self, x: u32, y: u32) -> &[SegmentId] {
        self.by_tile.get(&(x, y)).map_or(&[], Vec::as_slice)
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
        let s = ix
            .get(SegmentId {
                way_id: 102,
                index: 0,
            })
            .unwrap();
        assert_eq!(s.class, RoadClass::Motorway);
        assert_eq!(s.edge.local, 11);
        assert_eq!(ix.in_tile(1087, 1639).len(), 3);
        let tile: &[SegmentId] = ix.in_tile(1087, 1639); // borrowed, not copied
        assert_eq!(tile.len(), 3);
        assert!(ix.in_tile(0, 0).is_empty());
    }

    #[test]
    fn parses_index_with_key_column() {
        // v2 builds add a stable key column (segment_index.write_csv); this hub reads the first six by position.
        let csv = "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n\
                   102,0,46913240506450,motorway,1087,1639,0123456789abcdef\n";
        let ix = SegmentIndex::parse(csv).unwrap();
        assert_eq!(ix.len(), 1);
        for bad in [
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y,key\n102,0,46913240506450,motorway,1087,1639\n",
            "# version=v2\nway_id,index,edge_id,road_class,tile_x,tile_y\n102,0,46913240506450,motorway,1087,1639,0123456789abcdef\n",
        ] {
            assert!(SegmentIndex::parse(bad).is_err(), "{bad}");
        }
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
