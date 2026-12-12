#!/usr/bin/env bash
# 下载/暂存小米穿戴第三方 App 能力开放 SDK（XMS Wearable AAR）。
#
# 公开来源：Vela interconnect 官方文档附录的 interconnect 开发测试 demo ZIP。
# 该 AAR 为闭源厂商 SDK：只允许放在本地构建目录，绝不提交进仓库。
#
# 用法：
#   ./scripts/fetch-wear-sdk.sh            # 下载并解出 AAR 到 app/libs/
#   ./scripts/fetch-wear-sdk.sh --force    # 覆盖已存在的 AAR
#   ./scripts/fetch-wear-sdk.sh --zip /path/to/interconnect_dev_test_demo.zip
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$APP_DIR/.." && pwd)"
LIB_DIR="$APP_DIR/app/libs"

URL="https://cdn.cnbj3-fusion.fds.api.mi-img.com/quickapp-vela/interconnect_dev_test_demo.zip"
AAR_NAME="xms-wearable-lib_1.4_release.aar"
AAR_SHA256="9c40fd1c5409bb948523d503af71e2978ae522c35636afe7d64f474c0f6bc195"

FORCE=0
ZIP_PATH=""
while [ $# -gt 0 ]; do
  case "$1" in
    --force) FORCE=1; shift ;;
    --zip)
      [ $# -ge 2 ] || { echo "--zip 需要一个路径" >&2; exit 2; }
      ZIP_PATH="$2"; shift 2 ;;
    -h|--help)
      sed -n '2,13p' "$0"; exit 0 ;;
    *)
      echo "未知参数：$1" >&2; exit 2 ;;
  esac
done

TARGET="$LIB_DIR/$AAR_NAME"
if [ -f "$TARGET" ] && [ "$FORCE" -ne 1 ]; then
  echo "AAR 已存在：$TARGET"
  echo "如需重新下载，加 --force。"
  exit 0
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

if [ -n "$ZIP_PATH" ]; then
  [ -f "$ZIP_PATH" ] || { echo "找不到 ZIP：$ZIP_PATH" >&2; exit 1; }
  cp "$ZIP_PATH" "$WORK/demo.zip"
else
  echo "正在从官方 Vela 文档附件下载 interconnect demo（约 7 MB）..."
  command -v curl >/dev/null || { echo "需要 curl" >&2; exit 1; }
  curl -fL --retry 3 --connect-timeout 20 "$URL" -o "$WORK/demo.zip"
fi

echo "正在解包并校验 AAR..."
unzip -q "$WORK/demo.zip" -d "$WORK/demo"
FOUND="$(find "$WORK/demo" -type f -name "$AAR_NAME" | sed -n '1p')"
[ -n "$FOUND" ] || { echo "demo ZIP 中未找到 $AAR_NAME" >&2; exit 1; }

ACTUAL="$(sha256sum "$FOUND" | awk '{print $1}')"
if [ "$ACTUAL" != "$AAR_SHA256" ]; then
  echo "AAR 校验失败：" >&2
  echo "  期望 $AAR_SHA256" >&2
  echo "  实际 $ACTUAL" >&2
  echo "官方 demo 可能已更新；请人工确认后再更新脚本里的 AAR_SHA256。" >&2
  exit 1
fi

mkdir -p "$LIB_DIR"
cp "$FOUND" "$TARGET"
chmod 644 "$TARGET"

cat <<EOF
已放置：$TARGET
SHA-256：$ACTUAL

注意：
- 这是小米的闭源厂商 SDK，仅用于本地构建正式 APK；不得提交进 Git 仓库。
- android-companion/.gitignore 已忽略 app/libs/*.aar，构建脚本只在文件存在时打包它。
- release 包必须与手环端同包名、同签名，否则小米穿戴会拒绝互通。
EOF