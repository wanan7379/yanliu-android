#!/usr/bin/env bash
# 自主生成开发/测试用途的签名文件；生成结果一律落在被 .gitignore 忽略的 keystore/ 目录。
# 正式发布签名不可由本脚本替代：Android 沿用 yanting-release.jks，iOS/OHOS 上架需平台官方凭据。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/keystore"
KIND="${1:-android-test}"
ALIAS="${2:-yantingtest}"
DAYS=3650

usage() {
  cat <<'EOF'
用法: scripts/generate-signing.sh [android-test|ios-dev-selfsigned] [alias]

android-test          生成 keystore/yanting-test.jks + keystore/test-signing.properties
                      （Android 调试/测试包签名，不用于正式发版）
ios-dev-selfsigned    生成 keystore/yanting-ios-dev.p12 + .cer（自签，仅供本地调试，
                      真机安装与上架仍需 Apple 开发者证书与描述文件）
EOF
}

case "$KIND" in
  android-test|ios-dev-selfsigned) ;;
  -h|--help) usage; exit 0 ;;
  *) echo "未知类型: $KIND" >&2; usage >&2; exit 2 ;;
esac

mkdir -p "$OUT"
pass="$(openssl rand -hex 16)"
chmod 700 "$OUT"

if [ "$KIND" = "android-test" ]; then
  jks="$OUT/yanting-test.jks"
  props="$OUT/test-signing.properties"
  keytool -genkeypair -v -storetype PKCS12 \
    -keystore "$jks" -alias "$ALIAS" \
    -keyalg RSA -keysize 4096 -validity "$DAYS" \
    -storepass "$pass" -keypass "$pass" \
    -dname "CN=YanTing Test, OU=Personal, O=YanTing, L=Guangzhou, ST=Guangdong, C=CN" >/dev/null
  cat > "$props" <<EOF
storeFile=keystore/yanting-test.jks
storePassword=$pass
keyAlias=$ALIAS
keyPassword=$pass
EOF
  chmod 600 "$jks" "$props"
  echo "已生成 Android 测试签名：$jks"
  echo "配置模板：$props（注意：Gradle 默认读取 keystore.properties，测试签名需显式指定）"
  keytool -list -v -keystore "$jks" -storepass "$pass" -alias "$ALIAS" | grep -E "SHA256:|Valid from:"
else
  p12="$OUT/yanting-ios-dev.p12"
  cer="$OUT/yanting-ios-dev.cer"
  openssl req -x509 -newkey rsa:2048 -nodes -days "$DAYS" \
    -keyout "$OUT/yanting-ios-dev.key" -out "$cer" \
    -subj "/CN=YanTing Dev/O=YanTing/C=CN" >/dev/null 2>&1
  openssl pkcs12 -export -inkey "$OUT/yanting-ios-dev.key" -in "$cer" \
    -out "$p12" -name "$ALIAS" -passout "pass:$pass" >/dev/null 2>&1
  rm -f "$OUT/yanting-ios-dev.key"
  chmod 600 "$p12" "$cer"
  echo "已生成 iOS 自签调试证书：$p12 / $cer"
  echo "口令（仅本次显示，请自行保存）：$pass"
  echo "注意：自签证书无法直接安装到 iOS 真机或上架 App Store，需 Apple 开发者证书签名。"
fi
