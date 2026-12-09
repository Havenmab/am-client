#!/usr/bin/env bash
set -euo pipefail

# am-client 的构建交给 GitHub Actions：本机内存只有 1.8 GiB，跑不动 Gradle。
#
# 用法：
#   scripts/ci.sh build [--branch B] [--timeout 2400]
#   scripts/ci.sh release [--branch B] [--timeout 2400]
#   scripts/ci.sh logs
#   scripts/ci.sh watch [--sha SHA] [--timeout 2400]
#
# build = 推送当前 HEAD 到远端同名分支 → 等这次 push 触发的运行 → 成功则下载
# am-client-debug 产物并删除被它取代的旧包；失败则打印失败步骤日志里的关键行。
# release = 触发 release-test 工作流（R8 压缩 + debug 签名，仅供测试对比）→ 下载
# am-client-release-test 产物。分支必须已经推送。

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
# token 优先取项目自己的 .secrets/gh-token（已 gitignore），其次取 applemusic 工作区那份。
if [ -n "${AMCLIENT_TOKEN_FILE:-}" ]; then
  TOKEN_FILE=$AMCLIENT_TOKEN_FILE
elif [ -f "$ROOT/.secrets/gh-token" ]; then
  TOKEN_FILE="$ROOT/.secrets/gh-token"
else
  TOKEN_FILE="/home/havenmab/DSH-Workspace/applemusic/.secrets/gh-token"
fi
[ -f "$TOKEN_FILE" ] || { echo "找不到 token 文件：$TOKEN_FILE" >&2; exit 1; }
TOKEN=$(cat "$TOKEN_FILE")
REPO="${AMCLIENT_REPO:-Havenmab/am-client}"
API=https://api.github.com/repos/$REPO

api() { curl -sS -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" "$@"; }
die() { printf '%s\n' "$@" >&2; exit 1; }

# 下载包有一百多兆：临时目录无论成功失败都删掉，别把磁盘塞满。
TMP_DIRS=()
cleanup_tmp() { [ ${#TMP_DIRS[@]} -eq 0 ] || rm -rf -- "${TMP_DIRS[@]}"; }
trap cleanup_tmp EXIT

branch_of() { git rev-parse --abbrev-ref HEAD; }

pick_run() { # $1=sha → "id status conclusion"
  api "$API/actions/runs?per_page=20" | SHA="$1" EVENT="${2:-}" python3 -c '
import json, os, sys
sha = os.environ["SHA"]
event = os.environ["EVENT"]
runs = [r for r in json.load(sys.stdin).get("workflow_runs", [])
        if r["head_sha"] == sha and (event == "" or r["event"] == event)]
if runs:
    r = runs[0]
    print(r["id"], r["status"], r["conclusion"])
'
}

wait_run() { # $1=sha $2=timeout $3=event(optional)
  local deadline=$(( $(date +%s) + $2 ))
  local line=""
  while :; do
    line=$(pick_run "$1" "${3:-}")
    if [ -z "$line" ]; then
      echo "… 该提交还没有运行记录（等 15s）" >&2
    else
      echo " $(date +%H:%M:%S) $line" >&2
      local status
      status=$(echo "$line" | awk '{print $3}')
      case "$status" in
        success|failure|cancelled|timed_out|startup_failure|action_required) printf '%s\n' "$line"; return 0;;
      esac
    fi
    [ "$(date +%s)" -lt "$deadline" ] || { printf '%s\n' "$line"; return 0; }
    sleep 15
  done
}

print_failures() { # $1=run id
  local tmp; tmp=$(mktemp -d)
  TMP_DIRS+=("$tmp/x")
  api -L "$API/actions/runs/$1/logs" -o "$tmp/logs.zip" || die "拿不到日志"
  unzip -o -q "$tmp/logs.zip" -d "$tmp/x" || die "日志解不开"
  echo "=== 失败关键行 ==="
  # GitHub 把真正的失败原因写成 ##[error] 注解；没有注解时再退回扫编译/测试错误行。
  local annotations
  annotations=$(grep -rhF -e "##[error]" "$tmp"/x/*/* 2>/dev/null | sed -E 's/^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z //' | sort -u | head -20 || true)
  if [ -n "$annotations" ]; then
    printf '%s\n' "$annotations"
  else
    grep -rhE "e: file://|error:|FAILED|Execution failed|What went wrong|> Task .* FAILED" "$tmp"/x/*/* 2>/dev/null | sed -E 's/^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z //' | head -40 || true
  fi
  echo
  echo "完整日志已留在：$tmp/logs.zip"
}

download_apk() { # $1=run id $2=branch $3=artifact name $4=file prefix
  local tmp; tmp=$(mktemp -d)
  TMP_DIRS+=("$tmp")
  local aid
  aid=$(api "$API/actions/runs/$1/artifacts" | ARTIFACT="$3" python3 -c '
import json, os, sys
name = os.environ["ARTIFACT"]
print(next((a["id"] for a in json.load(sys.stdin).get("artifacts", []) if a["name"] == name), ""))')
  local apk
  if [ -n "$aid" ]; then
    api -L "$API/artifacts/$aid/zip" -o "$tmp/apk.zip"
    unzip -o -q "$tmp/apk.zip" -d "$tmp/apk"
    apk=$(find "$tmp/apk" -name '*.apk' | head -1)
  else
    # GitHub 的 Actions 存储额度很小（这个包一百多兆），打满时 upload-artifact 会被拒；工作流会把
    # 同一个包推到 ci-latest 发布里，产物库拿不到就退回发布资产。
    echo "这次运行没有 $3 产物（多半是存储额度满了），改从发布资产取…" >&2
    local asset
    asset=$(api "$API/releases?per_page=20" | ARTIFACT="$3" python3 -c '
import json, os, sys
name = os.environ["ARTIFACT"]
for release in json.load(sys.stdin):
    for a in release.get("assets", []):
        if a["name"].startswith(name) or (name.startswith("am-client-debug") and a["name"] == "app-debug.apk"):
            print(a["id"])
            raise SystemExit
print("")')
    [ -n "$asset" ] || die "发布资产里也没有 $3"
    curl -sS -L -H "Authorization: Bearer $TOKEN" -H "Accept: application/octet-stream" "$API/releases/assets/$asset" -o "$tmp/apk.zip" || die "下载发布资产失败"
    apk="$tmp/apk.zip"
  fi
  local out="$ROOT/$4-${2//\//-}-$(date +%Y-%m-%d-%H%M).apk"
  cp "$apk" "$out"
  echo "APK: $out"
  sha256sum "$out"
  # 只保留最新一包。
  find "$ROOT" -maxdepth 1 -type f -name "$4-*.apk" ! -name "$(basename "$out")" -print -delete
}

cmd_build() {
  local branch timeout=2400
  branch=$(branch_of)
  while [ $# -gt 0 ]; do
    case "$1" in
      --branch) branch="$2"; shift 2;;
      --timeout) timeout="$2"; shift 2;;
      *) die "未知参数 $1";;
    esac
  done
  [ "$branch" != "HEAD" ] || die "分离头指针，先切分支"
  local sha; sha=$(git rev-parse HEAD)
  echo "推送 $branch ($sha) → $REPO…" >&2
  git push "https://x-access-token:${TOKEN}@github.com/${REPO}.git" "HEAD:${branch}" 2>&1 \
    | sed "s|${TOKEN}|***|g" | tail -2 >&2
  echo "等 CI…" >&2
  local line; line=$(wait_run "$sha" "$timeout")
  [ -n "$line" ] || die "等不到运行"
  local run status conclusion; read -r run status conclusion <<< "$line"
  if [ "$conclusion" = "success" ]; then
    echo "CI 通过（run $run）"
    download_apk "$run" "$branch" am-client-debug am-client-debug
  else
    echo "CI 未通过：$conclusion（run $run）"
    print_failures "$run"
    exit 1
  fi
}

cmd_release() {
  local branch timeout=2400 payload=""
  branch=$(branch_of)
  while [ $# -gt 0 ]; do
    case "$1" in
      --branch) branch="$2"; shift 2;;
      --timeout) timeout="$2"; shift 2;;
      # 压缩版：staged 的 Cadence/Apple .so 压进 APK、安装时解压（95 MB -> ~55 MB），用于真机验 KD
      --compressed) payload=',"inputs":{"extract_native_libs":"true"}'; shift 1;;
      *) die "未知参数 $1";;
    esac
  done
  [ "$branch" != "HEAD" ] || die "分离头指针，先切分支"
  local sha; sha=$(git rev-parse HEAD)
  echo "触发 release-test（$branch @ $sha）…" >&2
  api -X POST "$API/actions/workflows/release-test.yml/dispatches" -d "{\"ref\":\"$branch\"${payload}}" >/dev/null \
    || die "触发失败（检查 token 的 Actions 权限）"
  local line; line=$(wait_run "$sha" "$timeout" workflow_dispatch)
  [ -n "$line" ] || die "等不到运行"
  local run status conclusion; read -r run status conclusion <<< "$line"
  if [ "$conclusion" = "success" ]; then
    echo "CI 通过（run $run）"
    download_apk "$run" "$branch" am-client-release-test am-client-release-test
  else
    echo "CI 未通过：$conclusion（run $run）"
    print_failures "$run"
    exit 1
  fi
}

cmd_logs() {
  local branch; branch=$(branch_of)
  local line; line=$(api "$API/actions/runs?branch=$branch&per_page=1" | python3 -c '
import json, sys
d = json.load(sys.stdin).get("workflow_runs", [])
print(d[0]["id"], d[0]["status"], d[0]["conclusion"]) if d else print("")')
  [ -n "$line" ] || die "该分支还没有运行"
  local run status conclusion; read -r run status conclusion <<< "$line"
  echo "run $run  $status/$conclusion"
  print_failures "$run"
}

cmd_watch() {
  local sha timeout=2400
  sha=$(git rev-parse HEAD)
  while [ $# -gt 0 ]; do
    case "$1" in
      --sha) sha="$2"; shift 2;;
      --timeout) timeout="$2"; shift 2;;
      *) die "未知参数 $1";;
    esac
  done
  sha=$(git rev-parse "$sha")
  local line; line=$(wait_run "$sha" "$timeout")
  [ -n "$line" ] || die "等不到运行"
  local run status conclusion; read -r run status conclusion <<< "$line"
  echo "run $run  $status/$conclusion"
  [ "$conclusion" = "success" ] || print_failures "$run"
}

case "${1:-}" in
  build) shift; cmd_build "$@";;
  release) shift; cmd_release "$@";;
  logs) shift; cmd_logs "$@";;
  watch) shift; cmd_watch "$@";;
  *) sed -n '4,14p' "${BASH_SOURCE[0]}"; exit 1;;
esac
