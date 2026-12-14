//! Write known speeds into a traffic file exactly as the hub's traffic writer does (`traffic/writer.rs`: the
//! `encode_speed` word into each edge's slot, then the tile header's last-update time), for the phone's port
//! (`android/core/.../traffic/TrafficTar.kt`) to be checked against byte for byte:
//! `cargo run --example write_test_speeds -- <traffic.tar> <unix-secs> <edge_id>=<km/h>...`.
//! Used by `bundle/tests/test_traffic_golden.py`, which writes the golden files.

use hub::traffic::edge_ref;
use hub::traffic::file::{encode_speed, TrafficFile};
use std::collections::BTreeSet;
use std::path::Path;

fn run(tar: &str, secs: &str, items: &[String]) -> anyhow::Result<usize> {
    let secs: u64 = secs.parse()?;
    let mut file = TrafficFile::open(Path::new(tar))?;
    let mut touched = BTreeSet::new();
    for item in items {
        let (edge, kmh) = item
            .split_once('=')
            .ok_or_else(|| anyhow::anyhow!("{item}: expected <edge_id>=<km/h>"))?;
        let e = edge_ref(edge.parse()?);
        file.set(e, encode_speed(kmh.parse()?));
        touched.insert(e.tile_id);
    }
    for tile in touched {
        file.touch(tile, secs);
    }
    file.flush_sync()?;
    Ok(items.len())
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [tar, secs, items @ ..] = args.as_slice() else {
        eprintln!("usage: write_test_speeds <traffic.tar> <unix-secs> <edge_id>=<km/h>...");
        std::process::exit(2);
    };
    match run(tar, secs, items) {
        Ok(n) => println!("ok {n}"),
        Err(e) => {
            eprintln!("error: {e:#}");
            std::process::exit(1);
        }
    }
}
