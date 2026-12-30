# Builds the program for others, and is read by the scripts beside it. Afterwards $built is where it is.
# Without the first part, the program would say where it was built, with the name of whoever built it.
private=$HOME
cargo_home=${CARGO_HOME:-$HOME/.cargo}
source=$(cd .. && pwd)
if command -v cygpath >/dev/null; then # Windows
    private=$(cygpath -w "$private")
    cargo_home=$(cygpath -w "$cargo_home")
    source=$(cygpath -w "$source")
else
    export CFLAGS="-ffile-prefix-map=$cargo_home=/cargo"
fi
split=$(printf '\037')
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$private=/home${split}--remap-path-prefix=$source=/ketchi${split}--remap-path-prefix=$cargo_home=/cargo"
cargo build --release --locked
built=${CARGO_TARGET_DIR:-target}/release/KetChi
if [ -f "$built.exe" ]; then
    built=$built.exe
fi
if grep -aqF "$private" "$built"; then
    echo "The program contains $private. It must not be given to anybody."
    exit 1
fi
