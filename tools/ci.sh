#!/usr/bin/env bash
# 砚听 · CI 入口（B10 接 CI）
#
# 一条命令、非零退出码，任何 CI（GitHub Actions / 本地 pre-push / 定时任务）都能直接调：
#   tools/ci.sh            # 编译 + 宿主机回归（不需要设备，约 3–6 分钟）
#   tools/ci.sh --with-device  # 额外跑设备层（需要 adb 连着已装的砚听）
#
# 为什么设备层默认不跑：设备层要一台开机、装着砚听的模拟器/真机，CI runner 上没有；
# 把它挂在 CI 里只会让流水线一直红。宿主机层已经能在「站点改版」时立刻报警。
#
# 步骤：
#   1. tools/dep_guard.py —— 依赖方向守护，分层不许反向（几秒，纯静态扫描）
#   2. :app:compileReleaseKotlin —— 编译红线，比 assemble 快得多（不打包、不签名）
#   3. tools/regress.sh host-only —— 直连各源关键接口，断言字段还在
#   4. regress_assert.py 就在 regress.sh 里，红了退出码非零
#
# 环境变量（都有默认值，能跑就不用设）：
#   JAVA_HOME —— 不设就用 PATH 上的 java（需 17）
#   ANDROID_HOME / ANDROID_SDK_ROOT —— 不设就读 local.properties 的 sdk.dir
#   GRADLE —— 不设就用仓库自带的 ./gradlew

set -u
cd "$(dirname "$0")/.." || exit 1

JAVA_HOME=${JAVA_HOME:-}
ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
GRADLE=${GRADLE:-./gradlew}
WITH_DEVICE=0
[ "${1:-}" = "--with-device" ] && WITH_DEVICE=1

t0=$(date +%s)
echo "=== 1/3 依赖方向守护（分层不许反向） ==="
python3 tools/dep_guard.py || { echo "✗ 依赖方向越界"; exit 1; }

echo
echo "=== 2/3 编译红线（:app:compileReleaseKotlin） ==="
# 4GB 机器的老问题：Gradle 的 journal 锁上一个进程没清干净会直接卡住
rm -f "$HOME/.gradle/caches/journal-1/journal-1.lock" \
      "$HOME/.gradle/caches/9.9.3/fileHashes/fileHashes.lock" 2>/dev/null
JAVA_HOME="$JAVA_HOME" ANDROID_HOME="$ANDROID_HOME" \
  "$GRADLE" :app:compileReleaseKotlin --no-daemon -x lint -x lintVitalRelease -x lintReportRelease \
  || { echo "✗ 编译红了"; exit 1; }

echo
echo "=== 3/3 解析回归（宿主机层，真打各源接口） ==="
if [ "$WITH_DEVICE" = "1" ]; then
  bash tools/regress.sh
else
  bash tools/regress.sh --host-only
fi
rc=$?

echo
echo "=== 完成，用时 $(( $(date +%s) - t0 ))s，退出码 $rc ==="
exit "$rc"
