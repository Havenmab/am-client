#!/usr/bin/env bash
# Stages the native libraries the Cadence engine needs into app/src/main/jniLibs/arm64-v8a.
#
# Twenty of the twenty-one files are Apple's own proprietary binaries (FairPlay, StoreServices,
# MediaPlatform, ICU, curl, ...). They are not ours to license and are therefore not committed to
# this repository: this script copies them out of a pinned Cadence checkout (or its published
# archive) and checks every hash against scripts/cadence-native.sha256.
#
#   scripts/fetch-cadence-native.sh              # download the pinned commit and stage it
#   CADENCE_DIR=../cadence scripts/fetch-cadence-native.sh   # copy from a local checkout instead
#   scripts/fetch-cadence-native.sh --check      # verify what is staged, change nothing
#   scripts/fetch-cadence-native.sh --force      # re-stage even if every hash already matches
#
# app/src/main/jniLibs/ is git-ignored, so a clean checkout has no engine until this ran once.
set -euo pipefail

CADENCE_REPO="dstdoll/cadence"
CADENCE_COMMIT="63cdde0d682d86605dbe36b958a6d5481ca6af31"
MANIFEST="scripts/cadence-native.sha256"
DEST="app/src/main/jniLibs/arm64-v8a"
# Written by scripts/build-cadence-native.sh: a locally rebuilt libcadence-native.so (patched) that
# this script must not overwrite with the upstream prebuilt.
LOCAL_MARKER="$DEST/local-native-build.txt"
LOCAL_NATIVE="libcadence-native.so"
# libc++_shared.so is also provided locally: Apple's 2019 build lacks symbols this app's own
# NDK-built libraries need, so the toolchain copy replaces it (docs/cadence-engine-integration.md §8.3).
LOCAL_CXX="libc++_shared.so"
LOCAL_CXX_MARKER="$DEST/local-libcxx.txt"

cd "$(dirname "$0")/.."

mode="stage"
case "${1:-}" in
    --check) mode="check" ;;
    --force) mode="force" ;;
    "") ;;
    *)
        echo "usage: $0 [--check|--force]" >&2
        exit 64
        ;;
esac

if [[ ! -f "$MANIFEST" ]]; then
    echo "missing $MANIFEST" >&2
    exit 66
fi

expected_names() { awk '{print $2}' "$MANIFEST"; }

verify_dir() {
    local dir="$1"
    local failed=0
    while read -r want name; do
        if [[ "$name" == "$LOCAL_NATIVE" && -f "$LOCAL_MARKER" ]]; then
            continue # keep the locally built library, see scripts/build-cadence-native.sh
        fi
        if [[ "$name" == "$LOCAL_CXX" && -f "$LOCAL_CXX_MARKER" ]]; then
            continue # keep the toolchain libc++, see docs/cadence-engine-integration.md §8.3
        fi
        local file="$dir/$name"
        if [[ ! -f "$file" ]]; then
            echo "missing: $name" >&2
            failed=1
            continue
        fi
        local got
        got="$(sha256sum "$file" | awk '{print $1}')"
        if [[ "$got" != "$want" ]]; then
            echo "hash mismatch: $name" >&2
            failed=1
        fi
    done <"$MANIFEST"
    return "$failed"
}

if [[ "$mode" == "check" ]]; then
    if verify_dir "$DEST"; then
        echo "cadence native libs staged and verified in $DEST"
        exit 0
    fi
    echo "cadence native libs are missing or out of date; run scripts/fetch-cadence-native.sh" >&2
    exit 1
fi

if [[ "$mode" != "force" ]] && verify_dir "$DEST" 2>/dev/null; then
    echo "cadence native libs already staged and verified; --force re-stages"
    exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
source_dir=""

if [[ -n "${CADENCE_DIR:-}" ]]; then
    source_dir="$CADENCE_DIR/backend/src/main/jniLibs/arm64-v8a"
    if [[ ! -d "$source_dir" ]]; then
        echo "CADENCE_DIR=$CADENCE_DIR has no backend/src/main/jniLibs/arm64-v8a" >&2
        exit 66
    fi
    echo "copying from local checkout: $source_dir"
else
    url="https://codeload.github.com/$CADENCE_REPO/tar.gz/$CADENCE_COMMIT"
    echo "downloading $url"
    curl -L --fail --silent --show-error --retry 3 --retry-delay 2 --max-time 600 \
        "$url" -o "$work/cadence.tar.gz"
    tar -xzf "$work/cadence.tar.gz" -C "$work" --strip-components=5 \
        "cadence-$CADENCE_COMMIT/backend/src/main/jniLibs/arm64-v8a"
    source_dir="$work/arm64-v8a"
fi

mkdir -p "$DEST"
while read -r want name; do
    if [[ "$name" == "$LOCAL_NATIVE" && -f "$LOCAL_MARKER" && "$mode" != "force" ]]; then
        echo "keeping locally built $LOCAL_NATIVE (recorded in $LOCAL_MARKER)"
        continue
    fi
    if [[ "$name" == "$LOCAL_CXX" && -f "$LOCAL_CXX_MARKER" && "$mode" != "force" ]]; then
        echo "keeping the toolchain $LOCAL_CXX (recorded in $LOCAL_CXX_MARKER)"
        continue
    fi
    cp -f "$source_dir/$name" "$DEST/$name"
done <"$MANIFEST"

if ! verify_dir "$DEST"; then
    echo "staged files do not match $MANIFEST" >&2
    exit 65
fi
echo "staged $(expected_names | wc -l) libraries into $DEST and verified every hash"
