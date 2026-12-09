#!/usr/bin/env bash
# Signs a built release APK with the repository's release keystore.
#
# The keystore and its passwords live in .secrets/ (git-ignored), never in the repository:
#   .secrets/am-client-release.jks
#   .secrets/release-keystore.properties   (storeFile/alias/storePassword/keyPassword)
#
#   scripts/sign-release.sh am-client-release-test-main-2026-12-09-1557.apk [-o out.apk]
#
# CI signs by itself once the four AMCLIENT_RELEASE_* secrets exist (release-test.yml); this script is
# the local fallback while they do not.
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
apk=${1:?用法: scripts/sign-release.sh <apk> [-o 输出路径]}
shift || true
out=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o|--out) out="$2"; shift 2;;
    *) echo "未知参数 $1" >&2; exit 64;;
  esac
done

props="$ROOT/.secrets/release-keystore.properties"
ks="$ROOT/.secrets/am-client-release.jks"
tool="$ROOT/.secrets/tools/uber-apk-signer.jar"
[ -f "$props" ] || { echo "缺少 $props" >&2; exit 1; }
[ -f "$ks" ] || { echo "缺少 $ks" >&2; exit 1; }
if [ ! -f "$tool" ]; then
  mkdir -p "$(dirname "$tool")"
  curl -sSL -o "$tool" \
    https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/uber-apk-signer-1.3.0.jar
fi

store_pass=$(grep '^storePassword=' "$props" | cut -d= -f2)
key_pass=$(grep '^keyPassword=' "$props" | cut -d= -f2)
alias=$(grep '^alias=' "$props" | cut -d= -f2)

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
java -jar "$tool" --apks "$apk" --ks "$ks" --ksAlias "$alias" \
  --ksPass "$store_pass" --ksKeyPass "$key_pass" --allowResign -o "$tmp" >/dev/null

signed=$(find "$tmp" -name '*-signed.apk' | head -1)
[ -n "$signed" ] || { echo "签名失败" >&2; exit 1; }
if [ -n "$out" ]; then
  cp "$signed" "$out"
else
  out="${apk%.apk}-signed.apk"
  cp "$signed" "$out"
fi
echo "APK: $out"
sha256sum "$out"
