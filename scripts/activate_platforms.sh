#!/usr/bin/env bash
# 将 platforms/* 下入库的原生壳源码复制到 Flutter 默认根目录（android/、ios/、ohos/）。
# 根目录副本被 .gitignore 忽略，只作本地构建使用；修改壳源码请改 platforms/* 再重新激活。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FORCE=0

usage() {
  cat <<'EOF'
用法: scripts/activate_platforms.sh [--force]

从 platforms/{android,ios,ohos} 复制原生壳到仓库根目录：
  --force  目标目录已存在时先删除再复制（请先确认本地改动已备份）
EOF
}

for arg in "$@"; do
  case "$arg" in
    --force) FORCE=1 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数: $arg" >&2; usage >&2; exit 2 ;;
  esac
done

activated=0
for platform in android ios ohos; do
  src="$ROOT/platforms/$platform"
  dst="$ROOT/$platform"
  if [ ! -d "$src" ]; then
    echo "跳过 $platform：platforms/$platform 尚无壳源码"
    continue
  fi
  if [ -e "$dst" ]; then
    if [ "$FORCE" -eq 0 ]; then
      echo "跳过 $platform：根目录 $platform/ 已存在（需要覆盖请加 --force）"
      continue
    fi
    rm -rf "$dst"
  fi
  cp -R "$src" "$dst"
  echo "已激活 $platform -> $platform/"
  activated=$((activated + 1))
done

echo "完成：激活 $activated 个平台。下一步：flutter pub get，然后 flutter run / flutter build。"
