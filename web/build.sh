#!/bin/sh
# Turns rust/ into public/core, which the page loads. Needs the wasm32-unknown-unknown target, wasm-bindgen
# 0.2.131 (in PATH or in WASM_BINDGEN) and a clang that knows wasm32, for example the one in Android's NDK.
set -eu
cd "$(dirname "$0")/rust"
ndk="${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk/27.3.13750724/toolchains/llvm/prebuilt/darwin-x86_64/bin"
export CC_wasm32_unknown_unknown="${CC_wasm32_unknown_unknown:-$ndk/clang}"
export AR_wasm32_unknown_unknown="${AR_wasm32_unknown_unknown:-$ndk/llvm-ar}"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$PWD/target}"
# Error messages name source files. Nobody needs to know where they were on this computer, and whose it is.
export CFLAGS_wasm32_unknown_unknown="-ffile-prefix-map=$HOME=home"
unset RUSTFLAGS
CARGO_ENCODED_RUSTFLAGS="$(printf '%s\037%s\037%s' --cfg 'getrandom_backend="wasm_js"' "--remap-path-prefix=$HOME=home")"
export CARGO_ENCODED_RUSTFLAGS
cargo build --release --locked --target wasm32-unknown-unknown
made="$CARGO_TARGET_DIR/made"
rm -rf "$made"
"${WASM_BINDGEN:-wasm-bindgen}" --target web --no-typescript --remove-name-section --remove-producers-section --out-dir "$made" \
  "$CARGO_TARGET_DIR/wasm32-unknown-unknown/release/ketchi_web.wasm"
if grep -qaF -e "$HOME" -e "$(id -un)" "$made"/* || grep -qaE '/(Users|home)/[A-Za-z0-9]' "$made"/*; then
  echo "Stopped: a path or name of this computer is inside the files. public/core is unchanged." >&2
  exit 1
fi
mkdir -p ../public/core
cp "$made"/* ../public/core/
sed -n 's/^name=\(.*\)$/{"name":"\1"}/p' ../../version.properties > ../public/version.json # the one version of phone, TV and web
ls -l ../public/core
