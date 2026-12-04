#!/usr/bin/env bash
set -euo pipefail

# am-client 的构建交给 GitHub Actions：本机内存只有 1.8 GiB，跑不动 Gradle。
#
# 用法：
#   scripts/ci.sh build [--branch B] [--timeout 2400]
#   scripts/ci.sh logs
#   scripts/ci.sh watch [--sha SHA] [--timeout 2400]
#
# build = 推送当前 HEAD 到远端同名分支 → 等这次 push 触发的运行 → 成功则下载
# am-client-debug 产物并删除被它取代的旧包；失败则打印失败步骤日志里的关键行。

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

branch_of() { git rev-parse --abbrev-ref HEAD; }

pick_run() { # $1=sha → "id status conclusion"
  api "$API/actions/runs?per_page=20" | SHA="$1" python3 -c '
import json, os, sys
sha = os.environ["SHA"]
runs = [r for r in json.load(sys.stdin).get("workflow_runs", []) if r["head_sha"] == sha]
if runs:
    r = runs[0]
    print(r["id"], r["status"], r["conclusion"])
'
}

wait_run() { # $1=sha $2=timeout
  local deadline=$(( $(date +%s) + $2 ))
  local line=""
  while :; do
    line=$(pick_run "$1")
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

download_apk() { # $1=run id $2=branch
  local tmp; tmp=$(mktemp -d)
  local aid
  aid=$(api "$API/actions/runs/$1/artifacts" | python3 -c '
import json, sys
print(next((a["id"] for a in json.load(sys.stdin).get("artifacts", []) if a["name"] == "am-client-debug"), ""))')
  [ -n "$aid" ] || die "这次运行没有 am-client-debug 产物"
  api -L "$API/actions/artifacts/$aid/zip" -o "$tmp/apk.zip"
  unzip -o -q "$tmp/apk.zip" -d "$tmp/apk"
  local apk; apk=$(find "$tmp/apk" -name '*.apk' | head -1)
  local out="$ROOT/am-client-debug-${2//\//-}-$(date +%Y-%m-%d-%H%M).apk"
  cp "$apk" "$out"
  echo "APK: $out"
  sha256sum "$out"
  # 只保留最新一包。
  find "$ROOT" -maxdepth 1 -type f -name 'am-client-debug-*.apk' ! -name "$(basename "$out")" -print -delete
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
    download_apk "$run" "$branch"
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
  logs) shift; cmd_logs "$@";;
  watch) shift; cmd_watch "$@";;
  *) sed -n '4,12p' "${BASH_SOURCE[0]}"; exit 1;;
esac
