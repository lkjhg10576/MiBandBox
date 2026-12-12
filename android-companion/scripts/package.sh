#!/usr/bin/env bash
# BandBox 伴侣（android-companion）打包工具。
#
# 两种通道，互斥：
#   --debug    mock 通道：不依赖 AAR，不发真实消息；用于模拟器/演示/联调。
#   --release  AAR 通道：必须存在小米穿戴 SDK AAR 与发行 JKS；签正式包。
#
# 用法：
#   ./scripts/package.sh --debug
#   ./scripts/package.sh --release
#   ./scripts/package.sh --release --fetch-sdk      # 缺 AAR 时先自动下载
#   ./scripts/package.sh --debug --skip-tests
#   ./scripts/package.sh --release --version-code 2 --out /tmp/bandbox-apk
#   ./scripts/package.sh --debug --version-name 0.2.0 --version-code 2  # 显式指定版本（默认跟随手环端）
#
# 产物目录：android-companion/builds/
#    BandBox-Companion-<versionName>-<versionCode>.debug.apk
#    BandBox-Companion-<versionName>-<versionCode>.release.apk
#    SHA256SUMS.txt / 说明.md
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$APP_DIR/.." && pwd)"

MODE=""
SKIP_TESTS=0
FETCH_SDK=0
VERSION_NAME=""
VERSION_CODE=""
OUT_DIR=""

usage() {
  sed -n '2,23p' "$0"
  exit 0
}

while [ $# -gt 0 ]; do
  case "$1" in
    --debug) MODE="debug"; shift ;;
    --release) MODE="release"; shift ;;
    --skip-tests) SKIP_TESTS=1; shift ;;
    --fetch-sdk) FETCH_SDK=1; shift ;;
    --version-name)
      [ $# -ge 2 ] && [ -n "$2" ] || { echo "--version-name 需要一个版本号" >&2; exit 2; }
      VERSION_NAME="$2"; shift 2 ;;
    --version-code)
      [ $# -ge 2 ] || { echo "--version-code 需要一个整数" >&2; exit 2; }
      VERSION_CODE="$2"; shift 2 ;;
    --out)
      [ $# -ge 2 ] || { echo "--out 需要一个目录" >&2; exit 2; }
      OUT_DIR="$2"; shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done

[ -n "$MODE" ] || { echo "必须指定 --debug 或 --release" >&2; usage; }
[ -n "$OUT_DIR" ] || OUT_DIR="$APP_DIR/builds/$MODE"

log() { printf '\n== %s ==\n' "$*"; }
die() { echo "错误：$*" >&2; exit 1; }

# ---------- SDK / Gradle 环境 ----------
SDK_DIR=""
if [ -f "$APP_DIR/local.properties" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' "$APP_DIR/local.properties" | sed -n '1p')"
fi
if [ -z "$SDK_DIR" ]; then
  SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
fi
[ -n "$SDK_DIR" ] && [ -d "$SDK_DIR" ] || die "找不到 Android SDK：请在 android-companion/local.properties 写 sdk.dir=/path/to/Sdk，或设置 ANDROID_HOME"

BUILD_TOOLS="$(ls -d "$SDK_DIR"/build-tools/* 2>/dev/null | sort -V | tail -1)"
[ -n "$BUILD_TOOLS" ] || die "找不到 build-tools（$SDK_DIR/build-tools）"
APKSIGNER="$BUILD_TOOLS/apksigner"
AAPT2="$BUILD_TOOLS/aapt2"
[ -x "$APKSIGNER" ] || die "找不到 apksigner：$APKSIGNER"
[ -x "$AAPT2" ] || die "找不到 aapt2：$AAPT2"

[ -x "$APP_DIR/gradlew" ] || die "找不到 gradlew：$APP_DIR/gradlew"

WATCH_VERSION="$(node -e "process.stdout.write(require(process.argv[1]).versionName)" "$ROOT_DIR/src/manifest.json" 2>/dev/null || true)"
[ -n "$WATCH_VERSION" ] || WATCH_VERSION="$(sed -n 's/.*"versionName" *: *"\([^"]*\)".*/\1/p' "$ROOT_DIR/src/manifest.json" | sed -n '1p')"
[ -n "$WATCH_VERSION" ] || die "无法从 src/manifest.json 读取 versionName"

# 默认 versionName 跟随手环端；--version-name 可显式覆盖（例如伴侣单独出 0.2.0 维护包）。
EFFECTIVE_VERSION="${VERSION_NAME:-$WATCH_VERSION}"
case "$EFFECTIVE_VERSION" in
  ''|*[!0-9A-Za-z._-]*) die "versionName 含非法字符：$EFFECTIVE_VERSION" ;;
esac

# ---------- release 前置检查 ----------
if [ "$MODE" = "release" ]; then
  if [ "$FETCH_SDK" -eq 1 ] && ! ls "$APP_DIR"/app/libs/*.aar >/dev/null 2>&1; then
    log "下载小米穿戴 SDK"
    "$SCRIPT_DIR/fetch-wear-sdk.sh"
  fi
  ls "$APP_DIR"/app/libs/*.aar >/dev/null 2>&1 || die "release 需要小米穿戴 SDK AAR：把 AAR 放到 android-companion/app/libs/，或加 --fetch-sdk。"
  [ -f "$APP_DIR/keystore.properties" ] || die "release 需要发行签名：先运行 scripts/make-keystore.sh"
  grep -q '^storeFile=' "$APP_DIR/keystore.properties" || die "keystore.properties 缺少 storeFile"
  STORE_FILE="$(sed -n 's/^storeFile=//p' "$APP_DIR/keystore.properties" | sed -n '1p')"
  # build.gradle.kts resolves storeFile relative to the app module, so do the same.
  case "$STORE_FILE" in
    /*) STORE_ABS="$STORE_FILE" ;;
    *) STORE_ABS="$APP_DIR/app/$STORE_FILE" ;;
  esac
  [ -f "$STORE_ABS" ] || die "keystore.properties 指向的 JKS 不存在：$STORE_ABS"
  grep -q '^storePassword=' "$APP_DIR/keystore.properties" || die "keystore.properties 缺少 storePassword"
  grep -q '^keyAlias=' "$APP_DIR/keystore.properties" || die "keystore.properties 缺少 keyAlias"

  CERT_CN="$(keytool -list -v -keystore "$STORE_ABS" -storepass "$(sed -n 's/^storePassword=//p' "$APP_DIR/keystore.properties" | sed -n '1p')" 2>/dev/null | sed -n 's/.*CN=\([^,]*\).*/\1/p' | sed -n '1p')"
  if [ "$CERT_CN" != "com.lkjhg.bandbox" ]; then
    die "发行 JKS 的 CN 必须是 com.lkjhg.bandbox（当前 '$CERT_CN'）；不要用 debug 证书。"
  fi
fi

# ---------- 构建参数 ----------
if [ "$MODE" = "debug" ]; then
  GRADLE_ARGS=(":app:assembleDebug")
else
  GRADLE_ARGS=(":app:assembleRelease" "-PbandboxTransport=xiaomi")
fi
if [ -n "$VERSION_NAME" ]; then
  GRADLE_ARGS+=("-PbandboxVersionName=$VERSION_NAME")
fi
if [ -n "$VERSION_CODE" ]; then
  case "$VERSION_CODE" in
    ''|*[!0-9]*) die "--version-code 必须是整数" ;;
  esac
  GRADLE_ARGS+=("-PbandboxVersionCode=$VERSION_CODE")
fi

if [ "$SKIP_TESTS" -eq 0 ]; then
  log "运行 Android 单测"
  ( cd "$APP_DIR" && ./gradlew :app:testDebugUnitTest )
fi

log "构建 $MODE 包"
( cd "$APP_DIR" && ./gradlew "${GRADLE_ARGS[@]}" )

if [ "$MODE" = "debug" ]; then
  APK="$APP_DIR/app/build/outputs/apk/debug/app-debug.apk"
else
  APK="$APP_DIR/app/build/outputs/apk/release/app-release.apk"
fi
[ -f "$APK" ] || die "构建完成但找不到 APK：$APK"

# ---------- 校验包信息 ----------
BADGING="$("$AAPT2" dump badging "$APK" | sed -n '1p')"
PKG_NAME="$(printf '%s' "$BADGING" | sed -n "s/.*package: name='\([^']*\)'.*/\1/p")"
VER_CODE="$(printf '%s' "$BADGING" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p")"
VER_NAME="$(printf '%s' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
[ "$PKG_NAME" = "com.lkjhg.bandbox" ] || die "包名不符：$PKG_NAME（必须是 com.lkjhg.bandbox）"
[ "$VER_NAME" = "$EFFECTIVE_VERSION" ] || die "versionName 与预期不一致：APK=$VER_NAME，预期=$EFFECTIVE_VERSION"

SIGN_INFO="$("$APKSIGNER" verify --print-certs "$APK" 2>&1 || true)"
if [ "$MODE" = "release" ]; then
  if printf '%s' "$SIGN_INFO" | grep -q "CN=Android Debug"; then
    die "release APK 是 debug 签名，不能作为正式包"
  fi
  if ! printf '%s' "$SIGN_INFO" | grep -q "CN=com.lkjhg.bandbox"; then
    die "release APK 签名 CN 不是 com.lkjhg.bandbox。签名输出：
$SIGN_INFO"
  fi
else
  if ! printf '%s' "$SIGN_INFO" | grep -q "CN=Android Debug"; then
    echo "提示：debug 包未使用标准 debug 签名（这不是错误，仅提示）。" >&2
  fi
fi

if [ "$MODE" = "release" ]; then
  SDK_FOUND=0
  while IFS= read -r dex; do
    # grep -c (not -q): -q closes the pipe early, unzip gets SIGPIPE, pipefail aborts.
    COUNT="$(unzip -p "$APK" "$dex" 2>/dev/null | grep -a -c "com/xiaomi/xms/wearable" || true)"
    if [ "${COUNT:-0}" -gt 0 ]; then
      SDK_FOUND=1
      break
    fi
  done < <(unzip -Z1 "$APK" | grep -E '^classes.*\.dex$' || true)
  [ "$SDK_FOUND" -eq 1 ] || die "release APK 中未找到小米穿戴 SDK 类（AAR 没被打进包）"
fi

# ---------- 产物归档 ----------
mkdir -p "$OUT_DIR"
BASENAME="BandBox-Companion-${VER_NAME}-${VER_CODE}.${MODE}.apk"
cp -f "$APK" "$OUT_DIR/$BASENAME"
chmod 644 "$OUT_DIR/$BASENAME"
( cd "$OUT_DIR" && sha256sum "$BASENAME" > SHA256SUMS.txt )

if [ "$MODE" = "release" ]; then
  AAR_LIST="$(ls "$APP_DIR"/app/libs/*.aar 2>/dev/null | xargs -r -n1 basename | paste -sd ', ' -)"
  SIGN_MODE="release JKS（CN=com.lkjhg.bandbox）"
  TRANSPORT="XiaomiWearTransport（AAR 真机通道，默认）"
else
  AAR_LIST="未使用（mock 构建不打包 AAR）"
  SIGN_MODE="debug 签名"
  TRANSPORT="MockWearTransport（模拟设备）"
fi

if [ -n "$VERSION_NAME" ]; then
  VERSION_SOURCE="显式指定；手环端当前 ${WATCH_VERSION}"
else
  VERSION_SOURCE="与手环端 src/manifest.json 对齐"
fi

cat > "$OUT_DIR/说明.md" <<EOF
# BandBox 伴侣 · ${VER_NAME}（versionCode ${VER_CODE}）· ${MODE}

- 包名：com.lkjhg.bandbox
- versionName：${VER_NAME}（${VERSION_SOURCE}）
- 打包模式：${MODE}
- 通信通道：${TRANSPORT}
- 签名：${SIGN_MODE}
- AAR：${AAR_LIST}
- 构建命令：cd android-companion && ./gradlew ${GRADLE_ARGS[*]}

## 产物

- ${BASENAME}
- SHA256SUMS.txt

## 说明

- debug 包用于模拟器 / 演示 / 联调（mock 通道），不能用于真实手环互通。
- release 包内置小米穿戴 SDK，必须与手环端同包名、同签名；安装前确保手机已装小米运动健康并连接手环。
EOF

log "完成"
echo "APK：$OUT_DIR/$BASENAME"
echo "摘要：$OUT_DIR/SHA256SUMS.txt"
echo "说明：$OUT_DIR/说明.md"
echo
echo "版本：$VER_NAME ($VER_CODE) / 包名：$PKG_NAME / 模式：$MODE"