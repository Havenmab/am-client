#!/usr/bin/env bash
# Stages And-Mix's libam_apple_schedule.so into the git-ignored jniLibs directory for a local
# build. The binary is NOT part of this repository: And-Mix ships no LICENSE, and the library is
# extracted from an And-Mix APK. Only stage it if you have the upstream authors' permission.
#
#   scripts/stage-andmix-native.sh /path/to/And-Mix-0.6.0-beta34.apk
#   ANDMIX_APK=/path/to/And-Mix.apk scripts/stage-andmix-native.sh
#
# Without it the app builds and runs; Smart 33/44 then uses the JSON AUX_REVERB fallback and the
# native TahoeSmartPcm tail is simply unavailable (TahoeSmartPcm.NATIVE_AVAILABLE == false).
set -euo pipefail

apk="${1:-${ANDMIX_APK:-}}"
if [[ -z "$apk" ]]; then
    echo "usage: $0 /path/to/And-Mix-*.apk (or set ANDMIX_APK)" >&2
    exit 64
fi
if [[ ! -f "$apk" ]]; then
    echo "APK not found: $apk" >&2
    exit 66
fi

cd "$(dirname "$0")/.."
dest="app/src/main/jniLibs/arm64-v8a"
mkdir -p "$dest"
unzip -p "$apk" lib/arm64-v8a/libam_apple_schedule.so > "$dest/libam_apple_schedule.so"
if [[ ! -s "$dest/libam_apple_schedule.so" ]]; then
    echo "failed to extract lib/arm64-v8a/libam_apple_schedule.so from $apk" >&2
    exit 65
fi
echo "staged $dest/libam_apple_schedule.so ($(stat -c%s "$dest/libam_apple_schedule.so") bytes)"
echo "sha256 $(sha256sum "$dest/libam_apple_schedule.so" | awk '{print $1}')"
echo "note: app/src/main/jniLibs is git-ignored; this file is for local/private builds only"
