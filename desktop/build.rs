//! Tells macOS where the player engine's own libraries are: inside KetChi, or in IINA, a free player that comes with them.
fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("macos") {
        for place in ["@executable_path/../Frameworks", "/Applications/IINA.app/Contents/Frameworks"] {
            println!("cargo:rustc-link-arg=-Wl,-rpath,{place}");
        }
    }
}
