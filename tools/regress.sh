#!/usr/bin/env bash
# 砚听 · 一条命令跑的解析回归底座（B10）
#
# 两层：
#   宿主机层 —— tools/parser_smoke.py：直连各源的关键接口，断言字段还在，不依赖设备；
#   设备层 —— 让 App 用真实请求把「当前开着的每个源」都搜一遍（tools/regress_assert.py 断言）。
#   设备层要 adb + 已装的砚听；没有设备就只跑宿主机层（打印 SKIP，不算失败）。
#
# 用法：
#   tools/regress.sh                 # 两层都跑（有设备才跑设备层）
#   tools/regress.sh --host-only     # 只跑宿主机层，CI 里最省
#   tools/regress.sh --device-only   # 只跑设备层
#   QUERY=周杰伦 tools/regress.sh     # 换关键词
#
# 退出码：任一层红就是 1。

set -u
cd "$(dirname "$0")/.." || exit 1

PKG=com.yanchi.music
QUERY=${QUERY:-jay}
ADB=${ADB:-adb}
MODE=${1:-both}
APP_JSON=regress-latest.json
rc=0

need() { command -v "$1" >/dev/null 2>&1; }

echo "=== 1/2 宿主机：关键接口字段断言 ==="
if [ "$MODE" != "--device-only" ]; then
  if need python3; then
    python3 tools/parser_smoke.py || { echo "✗ 宿主机层红了"; rc=1; }
  else
    echo "SKIP 没有 python3"
  fi
else
  echo "SKIP 本轮只要设备层"
fi

echo
echo "=== 2/2 设备：全源真实搜索回归 ==="
if [ "$MODE" != "--host-only" ]; then
  if ! need "$ADB"; then
    echo "SKIP 没有 adb 或没配 PATH（CI 里用 --host-only）"
  elif ! "$ADB" devices | grep -q "device$"; then
    echo "SKIP 没有连着的设备"
  else
    "$ADB" shell am force-stop "$PKG" >/dev/null 2>&1
    "$ADB" logcat -c >/dev/null 2>&1
    "$ADB" shell am start -n "$PKG/.MainActivity" \
      --ez yanting_regress true --es yanting_regress_query "$QUERY" >/dev/null

    OUT_DIR="/sdcard/Android/data/$PKG/files/regress"
    # 认日志不认文件时间：logcat 刚清过，看到「报告已写入」就一定是这一轮写的
    # （旧文件还躺在盘上也是上一轮的结果，拿它判绿就是自欺）
    written=0
    for _ in $(seq 1 60); do
      if "$ADB" logcat -d -s YanTing | grep -q "报告已写入"; then written=1; break; fi
      sleep 2
    done
    if [ "$written" != "1" ]; then
      echo "✗ 等不到这一轮的回归报告（adb logcat -d -s YanTing | grep regress 看细节）"
      rc=1
    else
      "$ADB" pull "$OUT_DIR/latest.json" "$APP_JSON" >/dev/null 2>&1
      echo "（App 端日志：adb logcat -d -s YanTing | grep regress）"
      python3 tools/regress_assert.py "$APP_JSON" || rc=1
    fi
  fi
else
  echo "SKIP 本轮只要宿主机层"
fi

echo
if [ "$rc" = "0" ]; then echo "全部通过"; else echo "有红的，见上"; fi
exit "$rc"
