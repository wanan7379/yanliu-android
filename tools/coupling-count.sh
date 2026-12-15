#!/bin/sh
# B9 常驻计数器：手写请求 / 裸 IO 线程
# 门槛：Request.Builder() ≤ 12（只剩 C 档）、源内 withContext(Dispatchers.IO) = 0
cd "$(dirname "$0")/../app/src/main/java/com/yanchi/music" || exit 1
RB=$(grep -r "Request.Builder()" --include=*.kt . | wc -l | tr -d ' ')
RBF=$(grep -rl "Request.Builder()" --include=*.kt . | wc -l | tr -d ' ')
WC=$(grep -r "withContext(Dispatchers.IO)" --include=*.kt . | wc -l | tr -d ' ')
SRCWC=$(grep -r "withContext(Dispatchers.IO)" --include=*.kt data/source | grep -v HttpSource.kt | wc -l | tr -d ' ')
echo "Request.Builder()  : $RB 处 / $RBF 文件   （门槛 ≤12）"
echo "withContext(IO)    : $WC 处 / 全工程       （允许 2 处单入口：Io.kt + HttpSource.io）"
echo "源内 withContext(IO): $SRCWC 处            （门槛 =0）"
echo "-- 明细 --"
grep -rc "Request.Builder()" --include=*.kt . | grep -v ":0" | sort -t: -k2 -rn
