//! Shows the damaged places of an MKV file: cargo run --release --example gaps FILE
use std::{env, fs::File, time::Instant};

fn main() {
    let file = File::open(env::args().nth(1).expect("which file?")).expect("can't open it");
    let started = Instant::now();
    let gaps = ketchi_core::gaps(&file, |_, at| at).expect("can't read it");
    for gap in gaps.iter().take(20) {
        let megabytes = (gap.end - gap.at) as f64 / 1e6;
        println!("{} ms to {:?} ms, {megabytes:.1} MB", gap.from, gap.to);
    }
    println!(
        "{} gaps in {:.1} s",
        gaps.len(),
        started.elapsed().as_secs_f64()
    );
}
