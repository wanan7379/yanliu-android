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
#   tools/build-release.sh --fresh              # 杀掉 daemon 从零来（只在怀疑状态坏了时用）
#
# 耗时会被记到 buildlogs/times.tsv：一列是日期、一列是任务、一列是秒数、
# 一列是 daemon/cold、最后一列是 ok/fail。慢的时候先看这个表，别猜。
#
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# 工具链不写死本机路径：JAVA_HOME 由环境提供（JDK 17），
# Android SDK 走 ANDROID_HOME / ANDROID_SDK_ROOT 或 local.properties 的 sdk.dir，
# Gradle 用仓库自带的 wrapper。
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
GRADLE="${GRADLE:-$ROOT/gradlew}"
AAPT2="${AAPT2:-${ANDROID_HOME:+$ANDROID_HOME/build-tools/37.0.0/aapt2}}"
LOG_DIR="$ROOT/buildlogs"

TASK=":app:assembleRelease"
WITH_LINT=0
LOCKS_ONLY=0
KEEP_DAEMON=1
FRESH=0
DEEP=0

while [ $# -gt 0 ]; do
  case "$1" in
    --lint)        WITH_LINT=1 ;;
    --task)        TASK="$2"; shift ;;
    --locks-only)  LOCKS_ONLY=1 ;;
    --keep-daemon) KEEP_DAEMON=1 ;;
    --fresh)       FRESH=1; KEEP_DAEMON=0 ;;
    --deep)        DEEP=1 ;;
    -h|--help)     sed -n '2,30p' "$0"; exit 0 ;;
    *) echo "未知参数：$1（--help 看用法）"; exit 2 ;;
  esac
  shift
done

say() { printf '\033[38;5;208m[砚听]\033[0m %s\n' "$*"; }

# ---------- 1. 清僵死进程与作废锁 ----------

# 默认复用 daemon：`--no-daemon` 意味着每次构建都现起一个 JVM、丢掉增量编译状态，
# 而这台机器上编译只占一两分钟，白扔的是每次的冷启动和重新哈希。
# 只有 `--fresh`（或上一轮被 OOM 打死、daemon 已经不在了）才清场。
DAEMON_UP=0
pgrep -f "GradleDaemon" >/dev/null 2>&1 && DAEMON_UP=1

if [ "$FRESH" -eq 1 ] && [ "$DAEMON_UP" -eq 1 ]; then
  say "杀掉 GradleDaemon（--fresh）：$(pgrep -f GradleDaemon | tr '\n' ' ')"
  pkill -f "GradleDaemon" 2>/dev/null
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    pgrep -f "GradleDaemon" >/dev/null 2>&1 || break
    sleep 0.5
  done
  pgrep -f "GradleDaemon" >/dev/null 2>&1 && pkill -9 -f "GradleDaemon" 2>/dev/null
  DAEMON_UP=0
fi

# 只删锁文件，不删缓存目录。
# 上一版把 fileHashes / executionHistory 整个删掉，结果每次都要重新哈希整个工程，

# R8 从 5 分钟涨到 10 分钟以上（00:08 那次就是这么被拖死的）。锁文件删掉没有副作用：
# 前提是 daemon 已经杀干净，没人正握着它。
# 锁文件名每个 Gradle 服务一个（fileHashes / fileContent / md-rule / md-supplier / workerMain …），
# 手写清单永远漏一个，而漏掉的那次代价是「等一分钟才发现又锁了」。
# 用**浅层 glob** 扫一层就够：`caches/9.9.3/<服务>/*.lock`。
# 千万别用 `find -recursive` 全扫——这台机器上遍历 ~/.gradle/caches 会卡十几分钟，
# 比列清单还慢（0.18.27 试过一次，只能强杀）。
shopt -s nullglob
LOCK_FILES=(
  "$HOME/.gradle/caches/journal-1/journal-1.lock"
  "$HOME/.gradle/caches"/*/*.lock
  "$HOME/.gradle/caches/9.9.3"/*/*.lock
  "$HOME/.gradle/daemon"/*/*.lock
  "$ROOT/.gradle"/*/*.lock
  "$ROOT/.gradle"/*/*/*.lock
)
shopt -u nullglob

cleaned=0
if [ "$DAEMON_UP" -eq 1 ] && [ "$FRESH" -eq 0 ]; then
  say "复用运行中的 GradleDaemon，不动锁（有人在用的时候删锁才是真的会把构建弄坏）"
else
  for f in "${LOCK_FILES[@]}"; do
    if [ -e "$f" ]; then rm -f "$f" && cleaned=$((cleaned + 1)); fi
  done
fi

# journal-1 只有内容损坏时才要整个删（表现为 "Unexpected lock protocol found in lock file"）
if [ "$DEEP" -eq 1 ]; then
  rm -rf "$HOME/.gradle/caches/journal-1" && cleaned=$((cleaned + 1))
  say "深清：journal-1 已整个删掉"
fi
say "清掉 $cleaned 个锁文件"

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

# 不再传 --no-daemon：它会让每次构建都现起一个用完就退的 JVM，
# 于是下一次照旧「无 daemon 可复用」，永远冷启动。要不要复用交给 Gradle 自己判。
# Kotlin 在独立 daemon 里编译时默认只给 448 MB（为了给 R8 让内存），
# 编 :ui 这种大模块会直接 `java.lang.OutOfMemoryError: Java heap space`。
# 改成在 gradle daemon 进程内编译：吃的就是那份 2816 MB 的堆，
# 而 R8 跑的时候 Kotlin 已经编完了，两边不抢（0.18.46 实测）。
ARGS=("$TASK" --console=plain "-Pkotlin.compiler.execution.strategy=in-process")
# 4) minifyReleaseWithR8 连续卡死四次（daemon 起来就不动、utime 不涨、load 18 但 CPU 0%）
#    的真因不是 R8 慢，是 daemon 堆 2816 MB 把 4 GB 机器的余量挤没了：R8 阶段
#    Memory manager 和 C2 抢不动，进程掉进 D 状态空转。堆压到 2200 MB 之后
#    同一条命令 6m47s 一次通过（0.18.52），RSS 峰值 2.7 GB，available 还剩 540 MB。
# 2026-12-29 补：这台 2 核机器上 G1 的并发 GC 线程会跟 R8 的 Memory manager 抢 CPU，
# 实测卡到 32 分钟、CPU 只有 28%（时间全在 GC 里转）。换 ParallelGC 并把 GC 线程钉在 2：
# R8 是吞吐型负载，Parallel 在这类小机器上一直更稳。workers 收到 1 —— R8 本来就单 worker，
# 多开只会让几个任务同时抢那点内存。
ARGS+=("-Dorg.gradle.jvmargs=-Xmx2200m -XX:MaxMetaspaceSize=640m -XX:+UseParallelGC -XX:ParallelGCThreads=2")
ARGS+=("-Dorg.gradle.workers.max=1")
if [ "$WITH_LINT" -eq 0 ]; then
  # 只有 release 变体有 lintVital；debug 包不受影响。
  # 三个任务都得排掉：只排 Analyze 的话，lintVitalReportRelease 会自己再分析一遍，
  # 内存照样被吃满（23:48 那次就是这么又卡住的）。
  # 用不带模块前缀的任务名：带 :model: 这类前缀会因为该模块没有这个任务而 "Task not found"。
  for t in lintVitalAnalyzeRelease lintVitalReportRelease lintVitalRelease; do
    ARGS+=("-x" "$t")
  done
fi

say "任务 $TASK"
say "日志 $LOG"
[ "$WITH_LINT" -eq 0 ] && say "已跳过 lintVital（要 lint 加 --lint）"

# ---------- 4. 跑 ----------

cd "$ROOT" || exit 1
T0=$(date +%s)
"$GRADLE" "${ARGS[@]}" > "$LOG" 2>&1
RC=$?

# 撞上锁就深清一次再重试；这不是"忽略错误"，是把已知的环境故障处理掉
if [ $RC -ne 0 ] && grep -q "Timeout waiting to lock\|Cannot create service of type\|lock protocol" "$LOG"; then
  say "撞上 gradle 锁，深清 journal-1 后重试一次"
  pkill -f "GradleDaemon" 2>/dev/null
  rm -rf "$HOME/.gradle/caches/journal-1" "$HOME/.gradle/caches/journal-1.lock"
  rm -rf "$HOME/.gradle/caches/9.9.3/fileHashes"
  "$GRADLE" "${ARGS[@]}" > "$LOG.retry" 2>&1
  RC=$?
  LOG="$LOG.retry"
fi

if [ $RC -ne 0 ]; then
  printf '%s\t%s\t%s\t%s\t%s\n' \
    "$(date '+%m-%d %H:%M')" "$TASK" "$(( $(date +%s) - T0 ))" \
    "$([ "$DAEMON_UP" -eq 1 ] && echo daemon || echo cold)" fail \
    >> "$LOG_DIR/times.tsv"
  say "构建失败（rc=$RC），最后 25 行："
  tail -25 "$LOG"
  exit $RC
fi

SPENT=$(( $(date +%s) - T0 ))
say "构建成功（${SPENT}s）"

# 每次记一行，方便回答「为什么这次又这么慢」：机器不会骗人，日志会
mkdir -p "$LOG_DIR"
printf '%s\t%s\t%s\t%s\t%s\n' \
  "$(date '+%m-%d %H:%M')" "$TASK" "$SPENT" "$([ "$DAEMON_UP" -eq 1 ] && echo daemon || echo cold)" ok \
  >> "$LOG_DIR/times.tsv"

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
    # 末尾必须有 `|| true`：脚本开了 pipefail，`head -1` 读一行就关管道，
    # aapt2 拿到 SIGPIPE（141），整条 pipeline 的退出码就变成 141，
    # 于是「构建成功」的脚本最后给调用方返回 141（正常情况都会误报失败）。
    { "$AAPT2" dump badging "$APK" 2>/dev/null || true; } | head -1 || true
  fi
fi
