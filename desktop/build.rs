//! Takes the version from the file that the phone and the TV use, too. And tells macOS where the player engine's own libraries are: inside KetChi, or in IINA, a free player that comes with them.
fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-changed=../version.properties");
    let versions = std::fs::read_to_string("../version.properties").expect("version.properties is in the folder above");
    let name = versions.lines().find_map(|line| line.strip_prefix("name=")).expect("it has a line with name=");
    println!("cargo:rustc-env=KETCHI_VERSION={}", name.trim());
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("macos") {
        for place in ["@executable_path/../Frameworks", "/Applications/IINA.app/Contents/Frameworks"] {
            println!("cargo:rustc-link-arg=-Wl,-rpath,{place}");
        }
    }
}
