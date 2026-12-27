#!/bin/bash
# Makes a new KetChi that installs over the last one: ./release.sh 0.2.0
# Puts KetChi-0.2.0.apk and its checksum in the folder above this one.
set -euo pipefail
cd "$(dirname "$0")"
name=${1:-}
[[ $name =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Say which version, for example: ./release.sh 0.2.0"; exit 1; }
key=${KETCHI_KEY:-$PWD/../KetChi-key}
[ -f "$key/ketchi.p12" ] || { echo "KetChi's key isn't in $key. Without it, phones refuse the update."; exit 1; }
apk="$PWD/../KetChi-$name.apk"
[ ! -e "$apk" ] || { echo "KetChi $name already exists. Choose a higher number."; exit 1; }
if [ -z "${JAVA_HOME:-}" ] && [ -d ../tools/jdk/Contents/Home ]; then export JAVA_HOME="$(cd ../tools/jdk/Contents/Home && pwd)"; fi
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
tools="$ANDROID_HOME/build-tools/35.0.1"

old=$(cat version.properties)
trap 'echo "Failed at line $LINENO."; printf "%s\n" "$old" > version.properties; echo "Stopped. No new version was made."' ERR
code=$(($(sed -n 's/^code=//p' version.properties) + 1))
printf '%s\n' "$old" | sed "s/^code=.*/code=$code/; s/^name=.*/name=$name/" > version.properties

(cd rust && "$HOME/.cargo/bin/cargo" test --locked --quiet)
./gradlew --console=plain --quiet lintRelease assembleRelease
built=app/build/outputs/apk/release/app-release.apk

# The same key as always, a higher number than before, and not a test build.
[ "$("$tools/apksigner" verify --print-certs "$built" | sed -n 's/.*certificate SHA-256 digest: //p')" = "$(cat "$key/fingerprint.txt")" ]
about=$("$tools/aapt2" dump badging "$built")
grep -q "^package: name='app.ketchi' versionCode='$code' versionName='$name'" <<< "$about"
[ "$(grep -c application-debuggable <<< "$about" || true)" = 0 ]
# Nothing about whoever built it, and no password.
password=$(sed -n 's/^password=//p' "$key/key.properties")
found=$(unzip -p "$built" | LC_ALL=C grep -acF -e "$HOME" -e "$password" || true)
[ "$found" = 0 ]

cp "$built" "$apk"
(cd .. && shasum -a 256 "KetChi-$name.apk" | tee "KetChi-$name.apk.sha256")
# For GitHub: the same name every time, so links to the latest version keep working.
mkdir -p ../KetChi-github
cp "$built" ../KetChi-github/KetChi.apk
(cd ../KetChi-github && shasum -a 256 KetChi.apk > KetChi.apk.sha256)
echo "KetChi $name (number $code) is ready: $(cd .. && pwd)/KetChi-$name.apk"
