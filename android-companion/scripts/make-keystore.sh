#!/usr/bin/env bash
# 从仓库既有的 PEM 证书生成**本地** release JKS 与 keystore.properties。
#
# 用途：android-companion/app/build.gradle.kts 只在 android-companion/keystore.properties
# 存在时读取签名配置；本脚本生成这两个文件，二者都已被 .gitignore 忽略，绝不入库。
#
# 输入：sign/release/certificate.pem + sign/release/private.pem（仓库既有发行证书）
# 输出：android-companion/bandbox-release.jks + android-companion/keystore.properties
#
# 用法：
#   bash android-companion/scripts/make-keystore.sh
#   bash android-companion/scripts/make-keystore.sh --force
#   BANDBOX_STORE_PASSWORD=xxx BANDBOX_KEY_PASSWORD=xxx bash android-companion/scripts/make-keystore.sh
set -euo pipefail

FORCE=0
if [ "${1:-}" = "--force" ]; then
  FORCE=1
elif [ -n "${1:-}" ]; then
  echo "未知参数：$1（只接受 --force）" >&2
  exit 2
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"          # android-companion/
REPO_ROOT="$(cd "$PROJECT_DIR/.." && pwd)"

CERT_PEM="$REPO_ROOT/sign/release/certificate.pem"
KEY_PEM="$REPO_ROOT/sign/release/private.pem"
JKS="$PROJECT_DIR/bandbox-release.jks"
PROPS="$PROJECT_DIR/keystore.properties"
ALIAS="bandbox"

for f in "$CERT_PEM" "$KEY_PEM"; do
  if [[ ! -f "$f" ]]; then
    echo "缺少输入证书：$f" >&2
    echo "请确认 sign/release/{certificate.pem,private.pem} 存在（sign/ 被 gitignore）。" >&2
    exit 1
  fi
done

command -v openssl >/dev/null 2>&1 || { echo "需要 openssl" >&2; exit 1; }
command -v keytool >/dev/null 2>&1 || { echo "需要 keytool（JDK）" >&2; exit 1; }

if [[ -f "$JKS" && "$FORCE" -ne 1 ]]; then
  echo "JKS 已存在：$JKS"
  echo "如需重新生成，加 --force（会更换口令，不影响已签 APK）。"
  exit 0
fi

CN="$(openssl x509 -in "$CERT_PEM" -noout -subject | tr -d '\n' | sed -n 's/.*CN *= *\([^,]*\).*/\1/p')"
if [[ "$CN" != "com.lkjhg.bandbox" ]]; then
  echo "证书 CN 必须等于包名 com.lkjhg.bandbox，当前为：'$CN'" >&2
  echo "小米穿戴只认与手环端同源的签名，禁止使用 debug 证书。" >&2
  exit 1
fi

# 口令：优先环境变量；否则生成随机口令。绝不使用固定弱口令。
STORE_PASS="${BANDBOX_STORE_PASSWORD:-}"
if [[ -z "$STORE_PASS" ]]; then
  STORE_PASS="$(openssl rand -base64 32 | tr -d '/+=\n' | cut -c1-28)"
fi
KEY_PASS="${BANDBOX_KEY_PASSWORD:-$STORE_PASS}"
if [[ -z "$STORE_PASS" ]]; then
  echo "口令生成失败" >&2
  exit 1
fi

TMP_P12="$(mktemp)"
trap 'rm -f "$TMP_P12"' EXIT

# PEM -> PKCS12 -> JKS（keytool 现代版本对 JKS 有警告，但 Android 构建仍接受）
openssl pkcs12 -export \
  -in "$CERT_PEM" \
  -inkey "$KEY_PEM" \
  -name "$ALIAS" \
  -out "$TMP_P12" \
  -passout "pass:$STORE_PASS"

rm -f "$JKS"
keytool -importkeystore \
  -srckeystore "$TMP_P12" -srcstoretype PKCS12 -srcstorepass "$STORE_PASS" \
  -destkeystore "$JKS" -deststoretype JKS -deststorepass "$STORE_PASS" \
  -destkeypass "$KEY_PASS" \
  -alias "$ALIAS" -noprompt >/dev/null

cat > "$PROPS" <<EOF
# 本地签名配置，已被 .gitignore 忽略，切勿提交。
storeFile=../bandbox-release.jks
storePassword=$STORE_PASS
keyAlias=$ALIAS
keyPassword=$KEY_PASS
EOF

chmod 600 "$JKS" "$PROPS"

echo "已生成：$JKS"
echo "已生成：$PROPS"
echo "证书主体 CN：$CN"
echo "两者均被 android-companion/.gitignore 忽略；keystore.properties 权限已设为 600。"
