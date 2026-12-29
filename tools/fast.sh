#!/usr/bin/env bash
#
# 砚听快编快测脚本。解决的是「每次都要等」——这台机器 2 核 4 GB 无 swap，
# 一轮全流程（编 :data + :ui → 199 单测 → 出包）要 7-8 分钟，其中一半是白等的。
#
# 实测数据（2026-12-28，同一台机器、同一份代码，全部现跑不是估）：
#
#   | 场景                          | 以前                         | 这个脚本            |
#   |-------------------------------|------------------------------|---------------------|
#   | 单测，data 没改                | 3m55s（每次带 --rerun 强制跑） | 16s（up-to-date 跳过）|
#   | 单测，data 改了                | 3m55s                        | 3m55s（该跑就跑）    |
#   | 改一行 ui 后重编                | 29s                          | 17s（+配置缓存）     |
#   | 什么都没改，只看编不编得过      | 13s                          | 8s                  |
#   | 出包                          | 348-379s                     | 同左（R8 省不掉）    |
#
# 三件事是收益来源，按大小排：
#   1) **单测不再无条件 --rerun**。以前那句 `--rerun` 是「怕 up-to-date 误判」，
#      代价是每轮 4 分钟；改成默认沿用 Gradle 的 up-to-date，真要强跑加 `--force`。
#   2) **按模块编**。只编 git 里真改了的模块，改一个 ui 文件就不必连 :data 一起叫醒。
#   3) **配置缓存**（gradle.properties 里开了）。配置阶段 12s → 3s，项目越大越值。
# 出包省不掉：R8 全量重跑 + 只编 arm64 已经在 tools/build-release.sh 里定死了。
#
# 用法：
#   tools/fast.sh                 # 按需：编改动模块 + data/core 改了才跑单测（不出包）
#   tools/fast.sh check           # 只编，看语法/类型有没有过
#   tools/fast.sh test            # 只跑单测（默认 up-to-date，--force 才 --rerun）
#   tools/fast.sh release         # 编 → 按需测 → 出包（一条龙，等价以前的手工三步）
#   tools/fast.sh apk             # 只出包（转调 build-release.sh，护栏都在那边）
#   tools/fast.sh doctor [--fix]  # 体检：可用内存 / daemon 占用 / 残留锁；--fix 现场修
#   tools/fast.sh --only ui       # 指定模块编，不看 git
#   tools/fast.sh --no-cc         # 这次不要配置缓存（怀疑缓存坏了时用）
#
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# 工具链不写死本机路径：JAVA_HOME 由环境提供（JDK 17），
# Android SDK 走 ANDROID_HOME / ANDROID_SDK_ROOT 或 local.properties 的 sdk.dir，
# Gradle 用仓库自带的 wrapper（版本钉在 gradle/wrapper/gradle-wrapper.properties）。
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
GRADLE="${GRADLE:-$ROOT/gradlew}"
LOG_DIR="$ROOT/buildlogs"
TIMES="$LOG_DIR/times.tsv"

CMD="auto"
FORCE=0
ONLY=""
NO_CC=0
FIX=0

while [ $# -gt 0 ]; do
  case "$1" in
    check|test|release|apk|doctor) CMD="$1" ;;
    --force)  FORCE=1 ;;
    --fix)    FIX=1 ;;
    --only)   ONLY="$2"; shift ;;
    --no-cc)  NO_CC=1 ;;
    -h|--help) sed -n '2,40p' "$0"; exit 0 ;;
    *) echo "未知参数：$1（--help 看用法）"; exit 2 ;;
  esac
  shift
done

say()  { printf '\033[38;5;208m[fast]\033[0m %s\n' "$*"; }
warn() { printf '\033[33m[fast]\033[0m %s\n' "$*"; }

MODULES="model core data player ui app"

# ---------- 环境：清锁 / 内存 ----------

# 只删锁文件，不删缓存目录。上一版曾把 fileHashes 整个删掉，
# 代价是每次重新哈希整个工程、R8 从 5 分钟涨到 10 分钟（build-release.sh 里记着）。
# 用**浅层 glob**，绝不对 ~/.gradle/caches 做 find —— 那在这台机器上会卡十几分钟。
clean_locks() {
  shopt -s nullglob
  local files=(
    "$HOME/.gradle/caches/journal-1/journal-1.lock"
    "$HOME/.gradle/caches"/*/*.lock
    "$HOME/.gradle/caches/9.9.3"/*/*.lock
    "$HOME/.gradle/daemon"/*/*.lock
    "$ROOT/.gradle"/*/*.lock
    "$ROOT/.gradle"/*/*/*.lock
  )
  shopt -u nullglob
  local n=0
  for f in "${files[@]}"; do [ -e "$f" ] && { rm -f "$f"; n=$((n + 1)); }; done
  echo "$n"
}

daemon_pids() { pgrep -f "GradleDaemon" 2>/dev/null | tr '\n' ' '; }

stop_daemon() {
  local p; p="$(daemon_pids)"
  [ -z "$p" ] && return 0
  warn "停 GradleDaemon（$p）——它常驻会吃掉 3 GB 左右，4 GB 机器上下一轮就没内存了"
  "$GRADLE" --stop >/dev/null 2>&1
  for _ in 1 2 3 4 5 6; do
    [ -z "$(daemon_pids)" ] && break
    sleep 0.5
  done
  [ -n "$(daemon_pids)" ] && pkill -9 -f "GradleDaemon" 2>/dev/null
  return 0
}

avail_mb() { awk '/MemAvailable/{printf "%d", $2/1024}' /proc/meminfo; }

# ---------- 跑一次 gradle，撞锁就清一次重试 ----------

# 参数：日志名 任务...
run_gradle() {
  local tag="$1"; shift
  mkdir -p "$LOG_DIR"
  local log="$LOG_DIR/$(date +%m%d-%H%M)-$tag.log"
  local args=("$@" --console=plain -Pkotlin.compiler.execution.strategy=in-process)
  # properties 里已经把配置缓存开成默认了（org.gradle.configuration-cache=true），
  # 所以这里只需要在「这次不想用」时显式关掉。
  if [ "$NO_CC" -eq 1 ]; then args+=(--no-configuration-cache); else args+=(--configuration-cache); fi

  local t0 rc
  t0=$(date +%s)
  ( cd "$ROOT" && "$GRADLE" "${args[@]}" ) >"$log" 2>&1
  rc=$?

  if [ $rc -ne 0 ] && grep -q "Timeout waiting to lock\|Cannot create service of type\|lock protocol\|lock daemon addresses" "$log"; then
    warn "撞上 gradle 作废锁 —— 停 daemon、清锁、重试一次（这不是忽略错误，是修环境）"
    stop_daemon
    clean_locks >/dev/null
    t0=$(date +%s)
    ( cd "$ROOT" && "$GRADLE" "${args[@]}" ) >"$log.retry" 2>&1
    rc=$?
    log="$log.retry"
  fi

  local spent=$(( $(date +%s) - t0 ))
  # 与 build-release.sh 记同一张表、同五列，doctor 里 tail 出来才不会错位
  printf '%s\t%s\t%s\t%s\t%s\n' \
    "$(date '+%m-%d %H:%M')" "$tag" "$spent" \
    "$([ -n "$(daemon_pids)" ] && echo daemon || echo cold)" \
    "$([ $rc -eq 0 ] && echo ok || echo fail)" >>"$TIMES"
  LAST_LOG="$log"
  LAST_SPENT=$spent
  return $rc
}

# 只清本脚本自己写的日志（文件名以 -check/-test/-release 结尾），最多留 40 份。
# build-release.sh 的日志和历史上手工跑的日志一律不碰：那是记录，删了就没法回答「上次为什么慢」。
# 这里必须 `rm -f --`：buildlogs 里有以 `--tests` 开头的历史文件名，
# 不带 -- 时 rm 会把它当选项（实测踩过一次：命令行报 rm: unrecognized option '--tests'）。
report_ok() {
  say "$1（${LAST_SPENT}s）—— 日志 ${LAST_LOG#$ROOT/}"
  local f
  ls -1t "$LOG_DIR"/*-check.log "$LOG_DIR"/*-check.log.retry           "$LOG_DIR"/*-test.log "$LOG_DIR"/*-test.log.retry 2>/dev/null \
    | tail -n +41 | while IFS= read -r f; do rm -f -- "$f"; done
  return 0
}

# ---------- 改动 → 模块 ----------

# git 里真改了的模块（顶层目录名对得上 M odules 才算）。
# 用 --porcelain -z 处理带空格的文件名，再用 tr 拆行。
changed_modules() {
  local paths
  paths=$( cd "$ROOT" && { git status --porcelain -z 2>/dev/null | tr '\0' '\n'; } | sed -n 's/^...//p' )
  local out=""
  for m in $MODULES; do
    if printf '%s\n' "$paths" | grep -q "^$m/"; then out="$out $m"; fi
  done
  echo "${out# }"
}

# 模块 → 编译任务。只编「本模块」，上游由 Gradle 自己按 up-to-date 处理。
compile_tasks() {
  local list="$1" tasks=""
  for m in $list; do
    [ -d "$ROOT/$m" ] || continue
    tasks="$tasks :$m:compileDebugKotlin"
  done
  echo "${tasks# }"
}

# ---------- 子命令 ----------

do_doctor() {
  local a; a=$(avail_mb)
  say "可用内存 ${a} MB"
  local p; p="$(daemon_pids)"
  if [ -n "$p" ]; then
    local rss=0 x
    for x in $p; do
      local r; r=$(awk '/VmRSS/{printf "%d", $2/1024}' "/proc/$x/status" 2>/dev/null || echo 0)
      rss=$((rss + r))
    done
    say "GradleDaemon ${p}RSS 合计 ${rss} MB"
  else
    say "GradleDaemon 没在跑（下次构建要冷启动，约 +45s）"
  fi
  shopt -s nullglob
  local locks=("$HOME/.gradle/caches"/*/*.lock "$HOME/.gradle/caches/9.9.3"/*/*.lock \
               "$HOME/.gradle/daemon"/*/*.lock "$ROOT/.gradle"/*/*.lock "$ROOT/.gradle"/*/*/*.lock)
  shopt -u nullglob
  # 关键区分：daemon 活着时这些 .lock 是**它在握着**，属正常，删了反而把构建弄坏；
  # 只有 daemon 不在、锁还在，才是上一轮被 kill 留下的作废锁。
  if [ -n "$p" ]; then
    say "锁文件 ${#locks[@]} 个（daemon 正握着，正常，不要清）"
  elif [ "${#locks[@]}" -gt 0 ]; then
    warn "作废锁 ${#locks[@]} 个（daemon 已不在却留着锁，下一轮构建会卡在 Timeout waiting to lock）："
    printf '    %s\n' "${locks[@]}"
  else
    say "锁文件 0 个"
  fi

  if [ -f "$ROOT/.gradle/configuration-cache/configuration-cache.properties" ] || \
     [ -d "$ROOT/.gradle/configuration-cache" ]; then
    local ccsize; ccsize=$(du -sm "$ROOT/.gradle/configuration-cache" 2>/dev/null | cut -f1)
    say "配置缓存 ${ccsize:-?} MB（--no-cc 可绕过；怀疑它坏了就 rm -rf .gradle/configuration-cache）"
  else
    say "配置缓存还没生成（下一轮构建会写）"
  fi

  if [ "$a" -lt 1500 ]; then
    warn "可用内存不足 1.5 GB：R8 要 2 GB 上下，这时候出包会卡在 minifyReleaseWithR8"
    # 修理由下面的 --fix 统一做（先停再清），这里只警告
  fi
  if [ "$FIX" -eq 1 ]; then
    # 先停 daemon 再清：反过来的话刚清掉的锁立刻被活进程重建，等于白清
    stop_daemon
    local n; n=$(clean_locks); say "清掉 $n 个锁文件，现在可用 $(avail_mb) MB"
  fi

  say "最近五次构建（buildlogs/times.tsv）："
  tail -5 "$TIMES" 2>/dev/null | sed 's/^/    /' || echo "    （还没有记录）"
}

do_check() {
  local mods="$1"
  if [ -z "$mods" ]; then
    say "git 里没有代码改动，跳过编译（--only <模块> 可以强制编一个）"
    return 0
  fi
  local tasks; tasks=$(compile_tasks "$mods")
  if [ -z "$tasks" ]; then
    say "改动的文件不在六个模块里（可能是 tools/ 或文档），不需要编"
    return 0
  fi
  say "按需编译：$mods → $tasks"
  run_gradle check $tasks
  local rc=$?
  if [ $rc -ne 0 ]; then
    say "编译失败，最后 30 行："
    tail -30 "$LAST_LOG"
    return $rc
  fi
  report_ok "编译通过"
  return 0
}

do_test() {
  local mods="$1"
  # 只有 data / core 有 test 源集。别的模块改了不必拉它们一起跑。
  if [ "$FORCE" -eq 0 ] && [ -n "$mods" ] && ! printf '%s\n' $mods | grep -Eqx 'data|core'; then
    say "改动不涉及 :data/:core（只有它们有单测），跳过单测；要强跑加 --force"
    return 0
  fi
  local tasks=(":data:testDebugUnitTest")
  [ -d "$ROOT/core/src/test" ] && tasks+=(":core:testDebugUnitTest")
  local args=()
  if [ "$FORCE" -eq 1 ]; then
    # 以前每次都带这个，代价是 3m55s。它的用途只有「怀疑 up-to-date 误判」。
    for t in "${tasks[@]}"; do args+=("$t" "--rerun"); done
    say "单测：强制重跑全部（--force）"
  else
    args=("${tasks[@]}")
    say "单测：沿用 Gradle up-to-date（没改就是跳过；要强跑加 --force）"
  fi
  run_gradle test "${args[@]}"
  local rc=$?
  if [ $rc -eq 0 ]; then
    local line
    line=$(python3 - "$ROOT" <<'PY' 2>/dev/null
import glob, sys, xml.etree.ElementTree as ET
root = sys.argv[1]
t = f = e = s = 0
for mod in ("data", "core"):
    for p in glob.glob(f"{root}/{mod}/build/test-results/testDebugUnitTest/TEST-*.xml"):
        r = ET.parse(p).getroot()
        t += int(r.get("tests")); f += int(r.get("failures"))
        e += int(r.get("errors")); s += int(r.get("skipped"))
print(f"用例 {t} 失败 {f} 错误 {e} 跳过 {s}")
PY
)
    say "单测通过：${line:-（没读到结果）}（${LAST_SPENT}s）"
    return 0
  fi
  say "单测失败，最后 30 行："
  tail -30 "$LAST_LOG"
  return $rc
}

do_apk() {
  [ -x "$ROOT/tools/build-release.sh" ] || { say "找不到 tools/build-release.sh"; return 1; }
  say "出包：交给 tools/build-release.sh（清锁/跳 lint/只编 arm64 的护栏都在那边）"
  ( cd "$ROOT" && ./tools/build-release.sh "$@" )
}

# ---------- 主流程 ----------

case "$CMD" in
  doctor) do_doctor; exit $? ;;
esac

if [ "$CMD" = "apk" ]; then do_apk; exit $?; fi

MODS="$ONLY"
if [ -z "$MODS" ]; then MODS="$(changed_modules)"; fi
[ -n "$MODS" ] && say "改动模块：$MODS" || say "改动模块：无"

case "$CMD" in
  check)
    do_check "$MODS"; exit $?
    ;;
  test)
    do_test "$MODS"; exit $?
    ;;
  release)
    # 编 → 按需测 → 出包。任何一步失败就停，不带着坏代码去跑 6 分钟的 R8。
    do_check "$MODS" || exit $?
    do_test "$MODS" || exit $?
    do_apk || exit $?
    ;;
  auto)
    do_check "$MODS" || exit $?
    do_test "$MODS" || exit $?
    say "下一步要安装包就跑：tools/fast.sh release（出包约 6 分钟，R8 省不掉）"
    ;;
esac
