#!/bin/sh
# Makes KetChi-windows-x86_64.zip, in desktop/dist or in the folder given. For Git's own shell on Windows.
set -e
cd "$(dirname "$0")/.."
out=${1:-dist}
. package/build.sh
name=KetChi-windows-x86_64
rm -rf "$out/$name" "$out/$name.zip"
mkdir -p "$out/$name"
cp THIRD-PARTY-LICENSES.txt "$out/$name/"
cp ../LICENSE "$out/$name/LICENSE.txt"
cp "$built" "$out/$name/KetChi.exe"
printf 'KetChi for Windows, an early test.\r\n\r\nIt needs the player engine mpv: put libmpv-2.dll into this folder, beside KetChi.exe.\r\nhttps://mpv.io/installation lists who builds it.\r\n' > "$out/$name/READ ME.txt"
(cd "$out" && 7z a -bso0 "$name.zip" "$name")
rm -rf "$out/$name"
echo "Made $out/$name.zip"
