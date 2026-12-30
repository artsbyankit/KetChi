#!/bin/sh
# Makes KetChi.app and a zip of it, in desktop/dist or in the folder given. It isn't signed by Apple.
set -e
cd "$(dirname "$0")/.."
out=${1:-dist}
if pgrep -f "$PWD/$out/KetChi.app/" >/dev/null; then
    echo "KetChi from $out is open. Close it, or name another folder."
    exit 1
fi
# Without this, the program would say where on this Mac it was built, with the user's name in it.
cargo_home=${CARGO_HOME:-$HOME/.cargo}
source=$(cd .. && pwd)
split=$(printf '\037')
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$cargo_home=/cargo${split}--remap-path-prefix=$source=/ketchi${split}--remap-path-prefix=$HOME=/home"
export CFLAGS="-ffile-prefix-map=$cargo_home=/cargo"
cargo build --release --locked
built=$(cargo metadata --no-deps --format-version 1 | sed 's/.*"target_directory":"\([^"]*\)".*/\1/')/release/KetChi
version=$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -1)
mkdir -p "$out"
app=$out/KetChi.app
new=$out/new.app
rm -rf "$new"
mkdir -p "$new/Contents/MacOS" "$new/Contents/Resources" "$out"/icon.iconset
cp "$built" "$new/Contents/MacOS/KetChi"
"$built" --icon "$out"/icon.tiff
for side in 16 32 128 256 512; do
    sips -z $side $side "$out"/icon.tiff -s format png --out "$out/icon.iconset/icon_${side}x${side}.png" >/dev/null
    sips -z $((side * 2)) $((side * 2)) "$out"/icon.tiff -s format png --out "$out/icon.iconset/icon_${side}x${side}@2x.png" >/dev/null
done
iconutil -c icns "$out"/icon.iconset -o "$new/Contents/Resources/KetChi.icns"
rm -rf "$out"/icon.iconset "$out"/icon.tiff
cat > "$new/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleName</key><string>KetChi</string>
<key>CFBundleDisplayName</key><string>KetChi</string>
<key>CFBundleIdentifier</key><string>app.ketchi.desktop</string>
<key>CFBundleExecutable</key><string>KetChi</string>
<key>CFBundleIconFile</key><string>KetChi</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>$version</string>
<key>CFBundleVersion</key><string>$version</string>
<key>LSMinimumSystemVersion</key><string>11.0</string>
<key>NSHighResolutionCapable</key><true/>
<key>NSSupportsAutomaticGraphicsSwitching</key><true/>
<key>LSApplicationCategoryType</key><string>public.app-category.video</string>
</dict></plist>
PLIST
cp THIRD-PARTY-LICENSES.txt ../LICENSE "$new/Contents/Resources/"
if grep -aqF "$HOME" "$new/Contents/MacOS/KetChi"; then
    echo "The program contains $HOME. It must not be given to anybody."
    exit 1
fi
codesign --force --sign - "$new" 2>/dev/null
rm -rf "$app"
mv "$new" "$app"
ditto -c -k --keepParent "$app" "$out/KetChi-mac-$(uname -m).zip"
echo "Made $app and its zip"
