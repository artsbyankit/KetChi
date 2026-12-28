#!/bin/bash
# Makes a new KetChi that installs over the last one: ./release.sh 0.2.0
# Puts KetChi-0.2.0.apk and its checksum in the folder above this one.
set -eEuo pipefail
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
./gradlew --console=plain --quiet :app:lintRelease :app:assembleRelease :tv:assembleRelease
# The same key as always, a higher number than before, not a test build, and nothing about whoever built it.
password=$(sed -n 's/^password=//p' "$key/key.properties")
# The key for finding subtitles is in there, but sealed. Without one, look for something that is never there.
subtitles=$(tr -d '[:space:]' < "$key/opensubtitles.txt" 2>/dev/null || true)
check() {
    [ "$("$tools/apksigner" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')" = "$(cat "$key/fingerprint.txt")" ]
    about=$("$tools/aapt2" dump badging "$1")
    grep -q "^package: name='$3' versionCode='$code' versionName='$name'" <<< "$about"
    grep -q "^native-code: '$2'\$" <<< "$about"
    [ "$(grep -c application-debuggable <<< "$about" || true)" = 0 ]
    [ "$(unzip -p "$1" | LC_ALL=C grep -acF -e "$HOME" -e "$password" -e "${subtitles:-$password}" || true)" = 0 ]
}
built=app/build/outputs/apk/release
check $built/app-arm64-v8a-release.apk arm64-v8a app.ketchi
tv=tv/build/outputs/apk/release/tv-release.apk
check $tv "arm64-v8a' 'armeabi-v7a" app.ketchi.tv

cp $built/app-arm64-v8a-release.apk "$apk"
(cd .. && shasum -a 256 "KetChi-$name.apk" | tee "KetChi-$name.apk.sha256")
# For GitHub: the same names every time, so links to the latest version keep working.
mkdir -p ../KetChi-github
cp "$apk" ../KetChi-github/KetChi.apk
cp $tv ../KetChi-github/KetChi-TV.apk
(cd ../KetChi-github && for file in KetChi KetChi-TV; do shasum -a 256 $file.apk > $file.apk.sha256; done)
echo "KetChi $name (number $code) is ready: $(cd .. && pwd)/KetChi-$name.apk"
