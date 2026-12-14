//! Check that a segment index matches a traffic file:
//! `cargo run --example check_segments -- <segments.csv> <traffic.tar>`.
//! Used by the server bundle tests on files built by setup.

use hub::traffic::file::TrafficFile;
use hub::traffic::SegmentIndex;
use std::path::Path;

fn run(csv: &str, tar: &str) -> anyhow::Result<usize> {
    let index = SegmentIndex::load(Path::new(csv))?;
    TrafficFile::open(Path::new(tar))?.validate(&index)?;
    Ok(index.len())
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [csv, tar] = args.as_slice() else {
        eprintln!("usage: check_segments <segments.csv> <traffic.tar>");
        std::process::exit(2);
    };
    match run(csv, tar) {
        Ok(n) => println!("ok {n}"),
        Err(e) => {
            eprintln!("error: {e:#}");
            std::process::exit(1);
        }
    }
}
