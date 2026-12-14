//! Check that a hub config loads: `cargo run --example check_config -- <path>`.
//! Used by the server bundle tests on generated configs.

fn main() {
    let Some(path) = std::env::args().nth(1) else {
        eprintln!("usage: check_config <hub.toml>");
        std::process::exit(2);
    };
    if let Err(e) = hub::config::load(std::path::Path::new(&path)) {
        eprintln!("error: {e:#}");
        std::process::exit(1);
    }
    println!("ok");
}
