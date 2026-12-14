//! Memory of the segment index at Georgia size (review I4): a synthetic list of ~1M rows (about 60 MB of text, the
//! size `packs.rs` expects for Georgia) is loaded, validated and swapped while an allocator counts live bytes. The
//! numbers are printed (`cargo test --release --test index_memory -- --nocapture`) and bounded, and the hub-only
//! bundle's `mem_limit` is set from them (bundle/hub-only/README.md).

use hub::traffic::SegmentIndex;
use std::alloc::{GlobalAlloc, Layout, System};
use std::io::Write;
use std::sync::atomic::{AtomicUsize, Ordering};

struct Counting;
static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, l: Layout) -> *mut u8 {
        let p = unsafe { System.alloc(l) };
        if !p.is_null() {
            let now = LIVE.fetch_add(l.size(), Ordering::Relaxed) + l.size();
            PEAK.fetch_max(now, Ordering::Relaxed);
        }
        p
    }
    unsafe fn dealloc(&self, p: *mut u8, l: Layout) {
        unsafe { System.dealloc(p, l) };
        LIVE.fetch_sub(l.size(), Ordering::Relaxed);
    }
    unsafe fn realloc(&self, p: *mut u8, l: Layout, new: usize) -> *mut u8 {
        let q = unsafe { System.realloc(p, l, new) };
        if !q.is_null() {
            if new > l.size() {
                let now = LIVE.fetch_add(new - l.size(), Ordering::Relaxed) + new - l.size();
                PEAK.fetch_max(now, Ordering::Relaxed);
            } else {
                LIVE.fetch_sub(l.size() - new, Ordering::Relaxed);
            }
        }
        q
    }
}

#[global_allocator]
static A: Counting = Counting;

const ROWS: u64 = 1_000_000;
const MB: f64 = 1024.0 * 1024.0;

/// A pack segment list: `rows` rows, keys offset by `shift` (a newer version shares all but `shift` keys).
fn write_list(path: &std::path::Path, version: &str, rows: u64, shift: u64) {
    let mut f = std::io::BufWriter::new(std::fs::File::create(path).unwrap());
    writeln!(f, "# version={version}\nway_id,index,edge_id,road_class,tile_x,tile_y,key").unwrap();
    let classes = ["motorway", "primary", "secondary", "tertiary", "residential", "service_other"];
    for i in 0..rows {
        let n = i + shift;
        // Looks like a real row: a 9-10 digit way id, an edge GraphId, a Georgia zoom-12 tile.
        writeln!(
            f,
            "{},{},{},{},{},{},{:016x}",
            100_000_000 + n * 7,
            n % 5,
            (n << 25) | (((n % 4000) + 700_000) << 3) | 2,
            classes[(n % 6) as usize],
            1080 + n % 90,
            1630 + (n / 90) % 90,
            n.wrapping_mul(0x9E37_79B9_7F4A_7C15),
        )
        .unwrap();
    }
}

/// Peak live bytes above what was live when [f] started, and what it left live.
fn measure<T>(f: impl FnOnce() -> T) -> (T, usize, usize) {
    let base = LIVE.load(Ordering::SeqCst);
    PEAK.store(base, Ordering::SeqCst);
    let out = f();
    let peak = PEAK.load(Ordering::SeqCst) - base;
    let kept = LIVE.load(Ordering::SeqCst).saturating_sub(base);
    (out, peak, kept)
}

#[test]
fn georgia_size_index_fits_the_hub_only_limit() {
    let dir = tempfile::tempdir().unwrap();
    let old = dir.path().join("old.csv");
    let new = dir.path().join("new.csv");
    write_list(&old, "2027-01-02", ROWS, 0);
    write_list(&new, "2027-02-02", ROWS, ROWS / 20); // a month later: 5 % of the keys changed
    let text_mb = std::fs::metadata(&old).unwrap().len() as f64 / MB;

    let (index, load_peak, index_kept) = measure(|| SegmentIndex::load_many(None, std::slice::from_ref(&old)).unwrap());
    assert_eq!(index.len() as u64, ROWS);
    let (ok, validate_peak, _) = measure(|| SegmentIndex::validate_list(std::fs::File::open(&new).unwrap()));
    ok.unwrap();
    // A refresh with a new version: the new union is built while the current one still serves.
    let (union, swap_peak, union_kept) = measure(|| SegmentIndex::load_many(None, &[new.clone(), old.clone()]).unwrap());
    drop(index);
    drop(union);

    println!(
        "list {text_mb:.0} MB, {ROWS} rows: index {:.0} MB kept (peak {:.0} MB while loading); validating a list peaks at \
         {:.0} MB; a two-version union is {:.0} MB (peak {:.0} MB, on top of the serving index)",
        index_kept as f64 / MB,
        load_peak as f64 / MB,
        validate_peak as f64 / MB,
        union_kept as f64 / MB,
        swap_peak as f64 / MB,
    );
    let rss = std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| s.lines().find(|l| l.starts_with("VmHWM:")).map(str::to_string));
    println!("process peak RSS (test harness and list writing included): {}", rss.as_deref().unwrap_or("n/a"));
    // About 34 bytes a row once built (it was ~170 with hash maps).
    assert!((index_kept as f64) < 45.0 * MB, "index {index_kept}");
    // Loading streams the text: it never holds the whole list (61 MB here).
    assert!((load_peak as f64) < 80.0 * MB, "load peak {load_peak}");
    // Validating builds no index.
    assert!((validate_peak as f64) < 40.0 * MB, "validate peak {validate_peak}");
    // The worst moment of a refresh (serving index + the new union being built) stays well inside 256 MB.
    let worst = index_kept + swap_peak;
    assert!((worst as f64) < 130.0 * MB, "refresh peak {worst}");
}
