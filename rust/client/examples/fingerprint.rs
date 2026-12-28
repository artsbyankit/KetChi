//! Prints what KetChi compares two copies of a movie by: cargo run -p ketchi-client --example fingerprint -- FILE

fn main() {
    let path = std::env::args().nth(1).expect("which file?");
    let file = std::fs::File::open(path).expect("can't open it");
    println!("{}", ketchi_client::fingerprint(file).expect("can't read it"));
}
