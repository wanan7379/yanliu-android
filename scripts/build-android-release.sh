#!/usr/bin/env bash
# 砚流 Android 正式出包：校验发布证书指纹与覆盖安装门槛，再构建 release APK/AAB。
# 私钥与口令只来自本地被忽略的 keystore.properties（或环境变量），绝不进仓库。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FLUTTER_BIN="${FLUTTER:-flutter}"
FORMAT=apk
BUILD_NAME=""
BUILD_NUMBER=""
BASELINE_VERSION_CODE=12310634
CERT_FILE="$ROOT/docs/signing/yanting-release-cert.pem"

usage() {
  cat <<'EOF'
用法: scripts/build-android-release.sh [--aab] [--build-name NAME] [--build-number CODE] [--flutter PATH]

默认产物：build/app/outputs/flutter-apk/app-release.apk（加 --aab 输出 app-release.aab）
前置条件：
  - 仓库根目录 keystore.properties 与 keystore/yanting-release.jks（已被 .gitignore 忽略）
    或 YANTING_STORE_FILE / YANTING_STORE_PASSWORD / YANTING_KEY_ALIAS / YANTING_KEY_PASSWORD
  - Android SDK / JDK 17 已安装；versionCode >= 12310634（保证覆盖 0.27.x 老包）
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --aab) FORMAT=aab ;;
    --build-name) BUILD_NAME="${2:-}"; shift ;;
    --build-number) BUILD_NUMBER="${2:-}"; shift ;;
    --flutter) FLUTTER_BIN="${2:-}"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数: $1" >&2; usage >&2; exit 2 ;;
  esac
  shift
done

echo "== 1. 读取发布签名配置 =="
props="$ROOT/keystore.properties"
declare -A KV=()
if [ -f "$props" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      ''|\#*) continue ;;
      *=*) KV["${line%%=*}"]="${line#*=}" ;;
    esac
  done < "$props"
fi

store_file="${YANTING_STORE_FILE:-${KV[storeFile]:-}}"
store_pass="${YANTING_STORE_PASSWORD:-${KV[storePassword]:-}}"
key_alias="${YANTING_KEY_ALIAS:-${KV[keyAlias]:-}}"
key_pass="${YANTING_KEY_PASSWORD:-${KV[keyPassword]:-}}"

for item in "storeFile:$store_file" "storePassword:$store_pass" "keyAlias:$key_alias" "keyPassword:$key_pass"; do
  if [ -z "${item#*:}" ]; then
    echo "缺少签名字段 ${item%%:*}：请放置 keystore.properties 或设置对应环境变量。" >&2
    exit 1
  fi
done

if [ "${store_file#/}" = "$store_file" ]; then
  store_file="$ROOT/$store_file"
fi
if [ ! -f "$store_file" ]; then
  echo "找不到 keystore 文件：$store_file" >&2
  exit 1
fi

echo "== 2. 校验证书指纹 =="
if [ ! -f "$CERT_FILE" ]; then
  echo "缺少公开证书：$CERT_FILE" >&2
  exit 1
fi
actual="$(
  keytool -list -v -keystore "$store_file" -storepass "$store_pass" -alias "$key_alias" 2>/dev/null \
    | awk '/SHA256:/ {gsub(/:/, "", $2); print toupper($2); exit}'
)"
expected="$(
  openssl x509 -in "$CERT_FILE" -noout -fingerprint -sha256 2>/dev/null \
    | awk -F= '{gsub(/:/, "", $2); print toupper($2)}'
)"
if [ -z "$actual" ] || [ "$actual" != "$expected" ]; then
  echo "证书指纹不匹配（keystore 与公开证书不一致，或别名/口令错误），已中止出包。" >&2
  exit 1
fi
echo "证书 SHA-256 一致：${expected}"

echo "== 3. 检查覆盖安装版本门槛 =="
if [ -z "$BUILD_NUMBER" ]; then
  version="$(sed -nE 's/^version:[[:space:]]*([^[:space:]]+).*/\1/p' "$ROOT/pubspec.yaml" | head -1)"
  BUILD_NUMBER="${version#*+}"
fi
if ! [[ "$BUILD_NUMBER" =~ ^[0-9]+$ ]] || [ "$BUILD_NUMBER" -lt "$BASELINE_VERSION_CODE" ]; then
  echo "versionCode=$BUILD_NUMBER 小于已发布基线 $BASELINE_VERSION_CODE，无法覆盖安装 0.27.x。" >&2
  echo "请用 --build-number 传入更大的版本号，或在 pubspec.yaml 中提升版本。" >&2
  exit 1
fi
echo "versionCode=$BUILD_NUMBER >= $BASELINE_VERSION_CODE"

echo "== 4. 激活平台壳并构建 =="
if [ ! -d "$ROOT/android" ]; then
  "$ROOT/scripts/activate_platforms.sh"
fi
cd "$ROOT"
"$FLUTTER_BIN" pub get
build_args=(--release)
if [ -n "$BUILD_NAME" ]; then build_args+=(--build-name "$BUILD_NAME"); fi
build_args+=(--build-number "$BUILD_NUMBER")
if [ "$FORMAT" = "aab" ]; then
  "$FLUTTER_BIN" build appbundle "${build_args[@]}"
else
  "$FLUTTER_BIN" build apk "${build_args[@]}"
fi

echo "== 5. 输出产物 =="
if [ "$FORMAT" = "aab" ]; then
  echo "$ROOT/build/app/outputs/bundle/release/app-release.aab"
else
  echo "$ROOT/build/app/outputs/flutter-apk/app-release.apk"
  if command -v apksigner >/dev/null 2>&1; then
    apksigner verify --print-certs "$ROOT/build/app/outputs/flutter-apk/app-release.apk" | grep -E "SHA-256|SHA-1" || true
  fi
fi
