//! Plays a second phone on a computer: `cargo run -p ketchi-link --example phone -- FOLDER`.
//! Then type `invite`, `new`, `join CODE`, `yes`, `no`, `cancel` or `forget`.
//! `id` prints who this is, and `trust ID ROOM host|guest` connects with somebody who was introduced.

use std::io::BufRead;
use std::time::Duration;

use ketchi_link::Link;

fn main() {
    let folder = std::env::args()
        .nth(1)
        .expect("a folder to keep the pairing in");
    std::fs::create_dir_all(&folder).unwrap();
    let link = std::sync::Arc::new(Link::start(folder.as_ref()).unwrap());
    let watched = link.clone();
    std::thread::spawn(move || {
        let mut last = String::new();
        loop {
            let now = format!(
                "{:?} room={:?} address={}",
                watched.state(),
                watched.room(),
                watched.address()
            );
            if now != last {
                println!("{now}");
                last = now;
            }
            std::thread::sleep(Duration::from_millis(200));
        }
    });
    for line in std::io::stdin().lock().lines() {
        let line = line.unwrap();
        match line.split_once(' ').unwrap_or((&line, "")) {
            ("invite", _) => link.invite(),
            ("new", _) => link.new_code(),
            ("join", code) => link.join(code),
            ("yes", _) => link.answer(true),
            ("no", _) => link.answer(false),
            ("cancel", _) => link.cancel(),
            ("forget", _) => link.forget_partner(),
            ("id", _) => println!("id={}", link.id()),
            ("trust", whom) => {
                let parts: Vec<&str> = whom.split(' ').collect();
                let fine = parts.len() == 3 && link.trust(parts[0], parts[1], parts[2] == "host");
                println!("trust={fine}");
            }
            _ => println!("invite, join CODE, yes, no, cancel or forget"),
        }
    }
}
