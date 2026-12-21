#!/usr/bin/env bash
#
# 砚听出包脚本。存在的唯一理由：这台机器只有 4 GB 内存、没有 swap。
#
# 三次事故都记在这里，别再手工重来一遍：
#   1) lint 会把 2.5 GB 吃满，只剩 12 MB 可用，CPU 掉到 25%，R8 之前就卡死
#      → 默认跳过六个模块的 lintVitalAnalyzeRelease；真要 lint 加 --lint
#   2) gradle 进程被 kill 后会留下三份作废锁，下一次构建直接 "Cannot create service"
#      → ~/.gradle/caches/journal-1、~/.gradle/caches/9.9.3/fileHashes、
#        ~/.gradle/daemon/9.9.3/registry.bin(.lock)，外加项目的 .gradle/9.9.3/*
#      → 每次开跑前先清
#   3) 上一轮被 kill 的 daemon 还活着时会占着锁
#      → 默认先杀 GradleDaemon；不想杀加 --keep-daemon
#
# 用法：
#   tools/build-release.sh                      # 出 release 包（跳过 lint）
#   tools/build-release.sh --lint               # 带上 lint（内存够大才用）
#   tools/build-release.sh --task :data:compileReleaseKotlin   # 只跑某个任务，验证脚本用
#   tools/build-release.sh --locks-only         # 只清锁和僵死进程，不出包
#
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/home/user/toolchain/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-/home/user/toolchain/android-sdk}"
GRADLE="${GRADLE:-/home/user/toolchain/gradle-9.9.3/bin/gradle}"
AAPT2="$ANDROID_HOME/build-tools/34.0.0/aapt2"
LOG_DIR="$ROOT/buildlogs"

TASK=":app:assembleRelease"
WITH_LINT=0
LOCKS_ONLY=0
KEEP_DAEMON=0

while [ $# -gt 0 ]; do
  case "$1" in
    --lint)        WITH_LINT=1 ;;
    --task)        TASK="$2"; shift ;;
    --locks-only)  LOCKS_ONLY=1 ;;
    --keep-daemon) KEEP_DAEMON=1 ;;
    -h|--help)     sed -n '2,30p' "$0"; exit 0 ;;
    *) echo "未知参数：$1（--help 看用法）"; exit 2 ;;
  esac
  shift
done

say() { printf '\033[38;5;208m[砚听]\033[0m %s\n' "$*"; }

# ---------- 1. 清僵死进程与作废锁 ----------

if [ "$KEEP_DAEMON" -eq 0 ]; then
  if pgrep -f "GradleDaemon" >/dev/null 2>&1; then
    say "杀掉上一轮残留的 GradleDaemon：$(pgrep -f GradleDaemon | tr '\n' ' ')"
    pkill -f "GradleDaemon" 2>/dev/null
    # daemon 收尾要一点时间，否则锁还没放
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      pgrep -f "GradleDaemon" >/dev/null 2>&1 || break
      sleep 0.5
    done
    pgrep -f "GradleDaemon" >/dev/null 2>&1 && pkill -9 -f "GradleDaemon" 2>/dev/null
  fi
fi

LOCK_PATHS=(
  "$HOME/.gradle/caches/journal-1"
  "$HOME/.gradle/caches/journal-1.lock"
  "$HOME/.gradle/caches/9.9.3/fileHashes"
  "$HOME/.gradle/daemon/9.9.3/registry.bin"
  "$HOME/.gradle/daemon/9.9.3/registry.bin.lock"
  "$ROOT/.gradle/9.9.3/fileHashes"
  "$ROOT/.gradle/9.9.3/fileChanges"
  "$ROOT/.gradle/9.9.3/executionHistory"
)

cleaned=0
for p in "${LOCK_PATHS[@]}"; do
  if [ -e "$p" ]; then rm -rf "$p" && cleaned=$((cleaned + 1)); fi
done
say "清掉 $cleaned 处缓存/锁"

# ---------- 2. 内存预检 ----------

AVAIL_KB=$(awk '/MemAvailable/{print $2}' /proc/meminfo)
AVAIL_MB=$((AVAIL_KB / 1024))
say "可用内存 ${AVAIL_MB} MB"
if [ "$AVAIL_MB" -lt 2500 ]; then
  say "警告：可用不到 2.5 GB，这次会很慢（R8 要 2 GB 上下）。先关掉模拟器/浏览器更稳"
fi

[ "$LOCKS_ONLY" -eq 1 ] && { say "--locks-only：清完就退出"; exit 0; }

# ---------- 3. 组参数 ----------

mkdir -p "$LOG_DIR"
LOG="$LOG_DIR/$(date +%m%d-%H%M)-${TASK//[:\/]/_}.log"

ARGS=("$TASK" --console=plain --no-daemon)
if [ "$WITH_LINT" -eq 0 ]; then
  # 只有 release 变体有 lintVital；debug 包不受影响
  for m in app data model player ui core; do
    ARGS+=("-x" ":$m:lintVitalAnalyzeRelease")
  done
fi

say "任务 $TASK"
say "日志 $LOG"
[ "$WITH_LINT" -eq 0 ] && say "已跳过 lintVital（要 lint 加 --lint）"

# ---------- 4. 跑 ----------

cd "$ROOT" || exit 1
"$GRADLE" "${ARGS[@]}" > "$LOG" 2>&1
RC=$?

if [ $RC -ne 0 ]; then
  say "构建失败（rc=$RC），最后 25 行："
  tail -25 "$LOG"
  if grep -q "Timeout waiting to lock\|Cannot create service of type" "$LOG"; then
    say "看起来又是锁的问题：重新跑一次本脚本即可（它开跑前会清锁）"
  fi
  exit $RC
fi

say "构建成功"

# ---------- 5. 报产物 ----------

APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
# 只有出包的任务才报 APK，不然跑个编译任务也会把上一版旧包当成果打印出来
case "$TASK" in
  *assemble*|*package*) ;;
  *) say "（$TASK 不是出包任务，不报 APK）"; exit 0 ;;
esac
if [ -f "$APK" ]; then
  SIZE=$(stat -c %s "$APK")
  STAMP=$(stat -c %y "$APK" | cut -d. -f1)
  say "APK  $APK"
  say "大小 $SIZE 字节（$((SIZE / 1024)) KB）  时间 $STAMP"
  if [ -x "$AAPT2" ]; then
    "$AAPT2" dump badging "$APK" 2>/dev/null | head -1
  fi
fi
