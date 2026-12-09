#!/bin/bash
# 用法: shot.sh <名字>  —— 发 EXTRA_SHOT 让 App 用 decorView.draw 出图，等稳定后拉回
set -e
ADB=/home/user/toolchain/android-sdk/platform-tools/adb
PKG=com.yanchi.music
NAME="$1"
DEST=/home/user/Doubao/chats/38451429259256834/reports/yanting-0.13.13/shots
mkdir -p "$DEST"

REMOTE_DIR=/sdcard/Android/data/$PKG/files/shots
$ADB shell am start -n $PKG/.MainActivity --es yanting_shot_path "$NAME.png" >/dev/null 2>&1
# 等 App 写完，并确认大小连续两次一致（避免拉到写了一半的 PNG）
prev=-1
for i in $(seq 1 20); do
  sleep 1
  cur=$($ADB shell stat -c %s $REMOTE_DIR/$NAME.png 2>/dev/null | tr -d '\r')
  if [ -n "$cur" ] && [ "$cur" != "$prev" ] && [ "$cur" -gt 4096 ]; then
    prev=$cur
    continue
  fi
  if [ -n "$cur" ] && [ "$cur" = "$prev" ]; then
    break
  fi
done
$ADB pull $REMOTE_DIR/$NAME.png "$DEST/$NAME.png" >/dev/null 2>&1
python3 - "$DEST/$NAME.png" <<'PY'
import sys
from PIL import Image
p=sys.argv[1]
try:
    im=Image.open(p); im.load()
    print(f"OK {p} {im.size}")
except Exception as e:
    print(f"BAD {p} {e}")
PY
