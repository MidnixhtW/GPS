//! The hub can reproduce pn-seg-v1 keys (P4 review I1): the shared vectors in packs/schema, recomputed from integer
//! microdegrees exactly as packs/README.md defines them.
use sha2::{Digest, Sha256};

fn coord(v: f64) -> String {
    let n = (v * 1_000_000.0).round() as i64;
    let sign = if n < 0 { "-" } else { "" };
    let a = n.abs();
    format!("{sign}{}.{:06}", a / 1_000_000, a % 1_000_000)
}

fn text(way_id: u64, shape: &[(f64, f64)]) -> String {
    let p = |(lon, lat): (f64, f64)| format!("{},{}", coord(lat), coord(lon));
    format!("pn-seg-v1|{way_id}|{}|{}|{}", p(shape[0]), p(shape[1]), p(shape[shape.len() - 1]))
}

#[test]
fn vectors_reproduce() {
    let raw = std::fs::read_to_string(concat!(env!("CARGO_MANIFEST_DIR"), "/../packs/schema/segment-key-vectors.json")).unwrap();
    let vectors: Vec<serde_json::Value> = serde_json::from_str(&raw).unwrap();
    assert!(vectors.len() >= 8);
    for v in &vectors {
        let shape: Vec<(f64, f64)> = v["shape"]
            .as_array()
            .unwrap()
            .iter()
            .map(|p| (p[0].as_f64().unwrap(), p[1].as_f64().unwrap()))
            .collect();
        let t = text(v["way_id"].as_u64().unwrap(), &shape);
        assert_eq!(t, v["text"].as_str().unwrap(), "{}", v["note"]);
        let hex: String = Sha256::digest(t.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(&hex[..16], v["key"].as_str().unwrap(), "{}", v["note"]);
    }
}
