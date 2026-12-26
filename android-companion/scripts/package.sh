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
#   ./scripts/package.sh --debug --dry-run          # 只算版本号，不构建
#   ./scripts/package.sh --release --version-code 2 --out /tmp/bandbox-apk
#   ./scripts/package.sh --debug --version-name 0.2.0 --version-code 2  # 显式指定版本（默认跟随手环端）
#
# versionCode 默认自动取号（照手环端 make-release.sh 的策略）：
#   扫全部 git worktree 的 android-companion/builds/*/{说明.md,APK 文件名}，
#   并上 app/build.gradle.kts 的默认 versionCode，取已用过的最大号 + 1。
#   显式 --version-code 可覆盖；打包成功后会把用过的最大号回写到 build.gradle.kts
#   默认值（只升不降），保证不带 -P 的 Android Studio 构建也不会拿到旧号。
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
DRY_RUN=0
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
    --dry-run) DRY_RUN=1; shift ;;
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

# 本机 /opt 的 Gradle 9.9.4 可直接用；否则回退项目 wrapper（9.9.4）。
# BANDBOX_GRADLE=/path/to/gradle 可显式覆盖。
GRADLE_BIN="${BANDBOX_GRADLE:-}"
if [ -z "$GRADLE_BIN" ]; then
  if [ -x /opt/gradle-9.9.4/bin/gradle ]; then
    GRADLE_BIN=/opt/gradle-9.9.4/bin/gradle
  else
    GRADLE_BIN="$APP_DIR/gradlew"
  fi
fi
[ -x "$GRADLE_BIN" ] || die "找不到 Gradle：$GRADLE_BIN（可用 BANDBOX_GRADLE 指定）"

WATCH_VERSION="$(node -e "process.stdout.write(require(process.argv[1]).versionName)" "$ROOT_DIR/src/manifest.json" 2>/dev/null || true)"
[ -n "$WATCH_VERSION" ] || WATCH_VERSION="$(sed -n 's/.*"versionName" *: *"\([^"]*\)".*/\1/p' "$ROOT_DIR/src/manifest.json" | sed -n '1p')"
[ -n "$WATCH_VERSION" ] || die "无法从 src/manifest.json 读取 versionName"

# 默认 versionName 跟随手环端；--version-name 可显式覆盖（例如伴侣单独出 0.2.0 维护包）。
EFFECTIVE_VERSION="${VERSION_NAME:-$WATCH_VERSION}"
case "$EFFECTIVE_VERSION" in
  ''|*[!0-9A-Za-z._-]*) die "versionName 含非法字符：$EFFECTIVE_VERSION" ;;
esac

# ---------- versionCode 自动取号 ----------
# 照手环端 make-release.sh：versionCode 必须严格递增（平台按「包名 + versionCode」判新旧，
# 同号/降号会被当成旧包拒收，覆盖安装也会被系统拦下）。伴侣的产物目录 builds/ 不入库，
# 取号真源因此是「本地已构建产物 + 源码默认值」：
#   ① 扫全部 git worktree 的 android-companion/builds/*/说明.md 与 APK 文件名；
#   ② 并上 app/build.gradle.kts 的默认 versionCode（不带 -P 的 Android Studio 构建用它）；
#   ③ 未显式传 --version-code 时取 max + 1。
GRADLE_FILE="$APP_DIR/app/build.gradle.kts"
WORKTREE_ROOTS=()
while IFS= read -r wt; do
  if [ -n "$wt" ]; then WORKTREE_ROOTS+=("$wt"); fi
done < <(git -C "$ROOT_DIR" worktree list --porcelain 2>/dev/null | sed -n 's/^worktree //p')
if [ "${#WORKTREE_ROOTS[@]}" -eq 0 ]; then WORKTREE_ROOTS=("$ROOT_DIR"); fi

read -r GRADLE_DEFAULT_CODE MAX_USED_CODE < <(node -e '
const fs = require("fs"), path = require("path")
const gradleFile = process.argv[1]
let gradleDefault = 0
try {
  // app/build.gradle.kts: (findProperty("bandboxVersionCode") as String?)?.toIntOrNull() ?: 1
  const m = /toIntOrNull\(\)\s*\?:\s*(\d+)/.exec(fs.readFileSync(gradleFile, "utf8"))
  if (m) gradleDefault = Number(m[1])
} catch (e) {}
let max = gradleDefault
for (const root of process.argv.slice(2)) {
  const builds = path.join(root, "android-companion", "builds")
  let names = []
  try { names = fs.readdirSync(builds) } catch (e) { continue }
  for (const name of names) {
    const dir = path.join(builds, name)
    let entries = []
    try {
      if (!fs.statSync(dir).isDirectory()) continue
      entries = fs.readdirSync(dir)
    } catch (e) { continue }
    // 说明.md 只写该目录最后一次构建的 versionCode（与手环端口径一致）
    try {
      const notes = fs.readFileSync(path.join(dir, "说明.md"), "utf8")
      const re = /versionCode[`]*\s*(\d+)/g
      let m
      while ((m = re.exec(notes))) {
        const n = Number(m[1])
        if (n > max) max = n
      }
    } catch (e) {}
    // APK 文件名带版本号，能兜住「说明.md 被覆盖成新号、旧包还留在目录里」的情况
    for (const f of entries) {
      const m = /BandBox-Companion-.*-(\d+)\.(?:debug|release)\.apk$/.exec(f)
      if (m) {
        const n = Number(m[1])
        if (n > max) max = n
      }
    }
  }
}
process.stdout.write(gradleDefault + " " + max + "\n")
' "$GRADLE_FILE" "${WORKTREE_ROOTS[@]}")

case "$GRADLE_DEFAULT_CODE" in ''|*[!0-9]*) die "无法从 app/build.gradle.kts 解析默认 versionCode" ;; esac
case "$MAX_USED_CODE" in ''|*[!0-9]*) die "读取已用过的最大 versionCode 失败" ;; esac

if [ -n "$VERSION_CODE" ]; then
  case "$VERSION_CODE" in
    ''|*[!0-9]*) die "--version-code 必须是整数" ;;
  esac
  CODE_SOURCE="显式指定；已用过的最大号 $MAX_USED_CODE"
  if [ "$VERSION_CODE" -lt "$MAX_USED_CODE" ]; then
    echo "⚠ --version-code $VERSION_CODE 小于已用过的最大 versionCode $MAX_USED_CODE：" >&2
    echo "  平台会当成旧包拒收，手机覆盖安装也可能被系统拦下（降级需先卸载）。" >&2
  fi
else
  VERSION_CODE=$((MAX_USED_CODE + 1))
  CODE_SOURCE="自动取号；已用过的最大号 $MAX_USED_CODE + 1"
fi

echo "== 版本 =="
echo "versionName：$EFFECTIVE_VERSION"
echo "versionCode：$VERSION_CODE（$CODE_SOURCE）"
echo "取号口径：扫全部 worktree 的 android-companion/builds/ + Gradle 默认值（$GRADLE_DEFAULT_CODE）"

if [ "$DRY_RUN" -eq 1 ]; then
  echo "（--dry-run：只计算版本，不构建）"
  exit 0
fi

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
# VERSION_CODE 已在取号段解析/计算完毕（自动取号或显式指定），始终显式传给 Gradle，
# 不依赖 build.gradle.kts 里的默认值。
GRADLE_ARGS+=("-PbandboxVersionCode=$VERSION_CODE")

if [ "$SKIP_TESTS" -eq 0 ]; then
  log "运行 Android 单测"
  ( cd "$APP_DIR" && "$GRADLE_BIN" :app:testDebugUnitTest )
fi

log "构建 $MODE 包"
( cd "$APP_DIR" && "$GRADLE_BIN" "${GRADLE_ARGS[@]}" )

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
  if [ -f "$APP_DIR/keystore.properties" ] && grep -q '^storeFile=.' "$APP_DIR/keystore.properties"; then
    if ! printf '%s' "$SIGN_INFO" | grep -q "CN=com.lkjhg.bandbox"; then
      die "已配置发行签名但 debug APK 签名 CN 不是 com.lkjhg.bandbox。签名输出：
$SIGN_INFO"
    fi
  elif ! printf '%s' "$SIGN_INFO" | grep -q "CN=Android Debug"; then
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

# ---------- 回写默认 versionCode ----------
# 照手环端把 versionCode 写回 src/manifest.json 的口径：把用过的最大号回写为
# build.gradle.kts 的默认值（只升不降），不带 -P 的 Android Studio 构建也不会拿到旧号。
node -e '
const fs = require("fs")
const file = process.argv[1], code = Number(process.argv[2])
const src = fs.readFileSync(file, "utf8")
const re = /(toIntOrNull\(\)\s*\?:\s*)(\d+)/
const m = re.exec(src)
if (!m) process.exit(2)
if (code <= Number(m[2])) process.exit(0)
fs.writeFileSync(file, src.replace(re, "$1" + code))
' "$GRADLE_FILE" "$VERSION_CODE" || {
  RC=$?
  if [ "$RC" -eq 2 ]; then
    echo "⚠ 没找到 build.gradle.kts 的默认 versionCode（toIntOrNull() ?: N），跳过回写；APK 内版本不受影响。" >&2
  else
    die "回写 app/build.gradle.kts 的默认 versionCode 失败"
  fi
}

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
  if printf '%s' "$SIGN_INFO" | grep -q "CN=com.lkjhg.bandbox"; then
    SIGN_MODE="release JKS（CN=com.lkjhg.bandbox，与发行包同源）"
  else
    SIGN_MODE="debug 签名"
  fi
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
- versionCode：${VER_CODE}（${CODE_SOURCE}）
- 打包模式：${MODE}
- 通信通道：${TRANSPORT}
- 签名：${SIGN_MODE}
- AAR：${AAR_LIST}
- 构建优化：release 启用 R8 full mode（压缩 + 混淆 + 优化）与资源裁剪（仅保留 zh / zh-rCN）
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