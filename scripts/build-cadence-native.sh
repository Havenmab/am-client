#!/usr/bin/env bash
# Rebuilds libcadence-native.so from the pinned Cadence source plus the patches in patches/
# (currently the sign-in dialog probe) and stages it into the git-ignored jniLibs, replacing the
# upstream prebuilt binary. The other twenty libraries stay as shipped by upstream.
#
#   scripts/build-cadence-native.sh            # CADENCE_DIR defaults to ../cadence
#   CADENCE_DIR=/path/to/cadence scripts/build-cadence-native.sh
#
# Needs a Rust toolchain that can build host build scripts, the `aarch64-linux-android` target, and
# the Android NDK (ANDROID_NDK_HOME, or the newest NDK under ANDROID_HOME). On Windows the MSVC host
# toolchain has no linker, so use the GNU host (rustup toolchain install stable-x86_64-pc-windows-gnu).
set -euo pipefail

cd "$(dirname "$0")/.."

CADENCE_DIR="${CADENCE_DIR:-../cadence}"
CRATE="$CADENCE_DIR/native/cadence-native-rs"
JNILIBS="$CADENCE_DIR/backend/src/main/jniLibs/arm64-v8a"
DEST="app/src/main/jniLibs/arm64-v8a"
MARKER="$DEST/local-native-build.txt"
API=29

[[ -d "$CRATE" ]] || { echo "no Cadence checkout at $CADENCE_DIR (set CADENCE_DIR)" >&2; exit 66; }

SDK_DIR="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null | tr -d '\r')}"
[[ -n "$SDK_DIR" ]] || SDK_DIR="$HOME/Android/Sdk"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK_DIR"/ndk/* 2>/dev/null | sort -V | tail -1)}"
[[ -n "${NDK:-}" && -d "$NDK" ]] || { echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2; exit 1; }
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) HOST_TAG=windows-x86_64; CLANG=clang.exe ;;
    Darwin) HOST_TAG=darwin-x86_64; CLANG=clang ;;
    *) HOST_TAG=linux-x86_64; CLANG=clang ;;
esac
BIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
SYSROOT="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/sysroot"
[[ -x "$BIN/$CLANG" ]] || { echo "no clang at $BIN/$CLANG" >&2; exit 1; }

# 1. Patches: apply the ones not applied yet, refuse when one neither applies nor reverses.
for patch in patches/cadence-native-*.patch; do
    [[ -e "$patch" ]] || continue
    if patch -p1 -N -f --dry-run -d "$CADENCE_DIR" <"$patch" >/dev/null 2>&1; then
        patch -p1 -d "$CADENCE_DIR" <"$patch" >/dev/null
        echo "applied $(basename "$patch")"
    elif patch -p1 -N -f -R --dry-run -d "$CADENCE_DIR" <"$patch" >/dev/null 2>&1; then
        echo "already applied: $(basename "$patch")"
    else
        echo "$patch neither applies nor reverses against $CADENCE_DIR" >&2
        exit 65
    fi
done

# 2. Cross-build. The Apple dylibs come from the checkout's jniLibs (build.rs points there).
# Windows' MSVC host toolchain relies on link.exe, which a Rust-only machine does not have; use the
# GNU host toolchain there (rustup toolchain install stable-x86_64-pc-windows-gnu).
CARGO=cargo
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*)
        # rustup names the channel, e.g. stable-x86_64-pc-windows-gnu.
        gnu_toolchain="$(rustup toolchain list 2>/dev/null | awk '/x86_64-pc-windows-gnu/ {print $1; exit}')"
        if [[ -n "$gnu_toolchain" ]]; then
            CARGO="cargo +$gnu_toolchain"
            rustup target list --installed --toolchain "$gnu_toolchain" 2>/dev/null | grep -q aarch64-linux-android \
                || rustup target add aarch64-linux-android --toolchain "$gnu_toolchain" >/dev/null
        fi
        ;;
esac
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/$CLANG"
# Target-scoped, so the host build scripts are not linked with Android flags.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C target-cpu=generic -C link-arg=--target=aarch64-linux-android$API -C link-arg=--sysroot=$SYSROOT -C link-arg=-Wl,-z,max-page-size=16384"
(cd "$CRATE" && $CARGO build --release --locked --target aarch64-linux-android)

# 3. Stage it exactly where the prebuilt used to be.
mkdir -p "$DEST"
"$BIN/llvm-strip" --strip-all "$CRATE/target/aarch64-linux-android/release/libcadence_native.so"
cp "$CRATE/target/aarch64-linux-android/release/libcadence_native.so" "$DEST/libcadence-native.so"

# The C++ exception guard resolves its personality routine from libc++_shared.so, so it must stay a
# hard dependency; upstream's build script checks the same thing.
"$BIN/llvm-readelf" -d "$DEST/libcadence-native.so" | grep -q 'NEEDED.*libc++_shared.so' \
    || { echo "libcadence-native.so lost its libc++_shared.so dependency" >&2; exit 1; }

{
    echo "built locally from $CADENCE_DIR with Rust $(rustc --version | awk '{print $2}')"
    echo "patches: $(ls patches/cadence-native-*.patch 2>/dev/null | tr '\n' ' ')"
    echo "sha256: $(sha256sum "$DEST/libcadence-native.so" | awk '{print $1}')"
} >"$MARKER"
echo "staged $DEST/libcadence-native.so ($(stat -c%s "$DEST/libcadence-native.so") bytes)"
