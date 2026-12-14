const EARTH_RADIUS_M: f64 = 6_371_000.0;
const MAX_LAT: f64 = 85.0511;

/// Round a coordinate to 4 decimal places (~10 m).
pub fn round_coord(v: f64) -> f64 {
    (v * 10_000.0).round() / 10_000.0
}

/// True if both values are finite and within Web Mercator bounds.
pub fn valid_lat_lon(lat: f64, lon: f64) -> bool {
    lat.is_finite()
        && lon.is_finite()
        && (-MAX_LAT..=MAX_LAT).contains(&lat)
        && (-180.0..=180.0).contains(&lon)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Tile {
    pub z: u8,
    pub x: u32,
    pub y: u32,
}

/// Slippy-map tile containing the point. Inputs should be valid (see `valid_lat_lon`);
/// results are clamped to the tile grid.
pub fn tile_for(lat: f64, lon: f64, z: u8) -> Tile {
    let n = (1u64 << z) as f64;
    let latr = lat.to_radians();
    let x = ((lon + 180.0) / 360.0 * n).floor();
    let y = ((1.0 - (latr.tan() + 1.0 / latr.cos()).ln() / std::f64::consts::PI) / 2.0 * n).floor();
    let max = n - 1.0;
    Tile {
        z,
        x: x.clamp(0.0, max) as u32,
        y: y.clamp(0.0, max) as u32,
    }
}

/// Parse `"12/x/y"` (zoom 12 only, x and y < 4096).
pub fn parse_tile12(s: &str) -> Option<Tile> {
    let mut parts = s.split('/');
    let z = parts.next()?;
    let x = parts.next()?;
    let y = parts.next()?;
    if parts.next().is_some() || z != "12" {
        return None;
    }
    let digits = |p: &str| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit());
    if !digits(x) || !digits(y) {
        return None;
    }
    let (x, y): (u32, u32) = (x.parse().ok()?, y.parse().ok()?);
    if x >= 4096 || y >= 4096 {
        return None;
    }
    Some(Tile { z: 12, x, y })
}

/// Haversine distance in metres.
pub fn distance_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let (p1, p2) = (lat1.to_radians(), lat2.to_radians());
    let dphi = p2 - p1;
    let dlambda = (lon2 - lon1).to_radians();
    let a = (dphi / 2.0).sin().powi(2) + p1.cos() * p2.cos() * (dlambda / 2.0).sin().powi(2);
    2.0 * EARTH_RADIUS_M * a.sqrt().asin()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rounds_to_4_decimals() {
        assert_eq!(round_coord(40.712_849_9), 40.7128);
        assert_eq!(round_coord(-73.006_06), -73.0061);
    }

    #[test]
    fn rejects_bad_coords() {
        assert!(valid_lat_lon(40.0, -73.0));
        assert!(!valid_lat_lon(f64::NAN, 0.0));
        assert!(!valid_lat_lon(0.0, f64::INFINITY));
        assert!(!valid_lat_lon(86.0, 0.0));
        assert!(!valid_lat_lon(0.0, 180.1));
    }

    #[test]
    fn tile_math_matches_osm() {
        let t = tile_for(40.7128, -74.0060, 12);
        assert_eq!((t.x, t.y), (1205, 1540));
    }

    #[test]
    fn parses_only_z12() {
        assert_eq!(
            parse_tile12("12/1205/1539").map(|t| (t.x, t.y)),
            Some((1205, 1539))
        );
        for bad in ["13/1/1", "12/4096/0", "12/1", "abc", "12/-1/2"] {
            assert!(parse_tile12(bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn distance_is_sane() {
        let d = distance_m(40.0, -73.0, 40.001, -73.0);
        assert!((d - 111.2).abs() < 1.0);
    }
}
