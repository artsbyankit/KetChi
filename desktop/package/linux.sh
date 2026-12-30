#!/bin/sh
# Makes KetChi-linux-....tar.gz, in desktop/dist or in the folder given.
set -e
cd "$(dirname "$0")/.."
out=${1:-dist}
. package/build.sh
name=KetChi-linux-$(uname -m)
rm -rf "$out/$name"
mkdir -p "$out/$name"
cp THIRD-PARTY-LICENSES.txt ../LICENSE "$out/$name/"
cp "$built" "$out/$name/KetChi"
chmod 755 "$out/$name/KetChi"
cat > "$out/$name/READ ME.txt" <<'TEXT'
KetChi for Linux, an early test. It needs Ubuntu 24.04 or something as new.

1. Install the player engine: sudo apt install libmpv2
   (On Fedora: sudo dnf install mpv-libs)
2. Open KetChi in this folder.
TEXT
tar -czf "$out/$name.tar.gz" -C "$out" "$name"
rm -rf "$out/$name"
echo "Made $out/$name.tar.gz"
