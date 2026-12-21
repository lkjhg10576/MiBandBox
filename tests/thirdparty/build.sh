#!/usr/bin/env bash
# 拉取并构建第三方快应用 rpk（本地忽略目录，不入库、不打入 BandBox）。
#
# 产物落在 <repo>/.shots/thirdparty/（.shots/ 已被 .gitignore 忽略）。
# 手机大亨用本地已有 rpk；其余三个从公开源码克隆后用仓库自带 aiot-toolkit 构建。
#
# 用法：
#   bash tests/thirdparty/build.sh
#   bash tests/thirdparty/build.sh --skip-clone      # 复用已克隆源码只重新构建
#
# 依赖：node + 仓库 node_modules/.bin/aiot（AIoT-IDE 自带），网络可访问 GitHub。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DEST="$ROOT/.shots/thirdparty"
# 克隆源码必须放在仓库之外：aiot build 会扫描仓库内所有 .ux，
# 残留的第三方源码工程会让主仓构建报 missing feature（system.fetch/system.network）。
SRC="${THIRDPARTY_SRC:-$(dirname "$ROOT")/MiBandBox-thirdparty/src}"
PHONE_TYCOON_LOCAL="/media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/PhoneTycoon/phone-tycoon-vela/dist/com.lkjhg.phonetycoon.debug.0.0.1.rpk"
AIOT="$ROOT/node_modules/.bin/aiot"
SKIP_CLONE=0
[ "${1:-}" = "--skip-clone" ] && SKIP_CLONE=1

mkdir -p "$DEST" "$SRC"

clone() {  # dir repo branch
  if [ "$SKIP_CLONE" = "1" ] && [ -d "$SRC/$1/.git" ]; then
    echo "复用 $SRC/$1"
    return
  fi
  rm -rf "$SRC/$1"
  if [ -n "$3" ]; then
    git clone --depth 1 -b "$3" "$2" "$SRC/$1"
  else
    git clone --depth 1 "$2" "$SRC/$1"
  fi
}

# aiot-toolkit 的 jsc 步骤按 <project>/node_modules/@aiot-toolkit/jsc 解析，
# 第三方仓自身不带依赖，这里软链到主仓的一份。
link_jsc() {
  mkdir -p "$SRC/$1/node_modules/@aiot-toolkit"
  ln -sfn "$ROOT/node_modules/@aiot-toolkit/jsc" "$SRC/$1/node_modules/@aiot-toolkit/jsc"
}

build() {  # dir rpk-basename
  echo "== build $1 =="
  link_jsc "$1"
  ( cd "$SRC/$1" && "$AIOT" build --enable-jsc >/tmp/tp-build-$1.log 2>&1 ) || {
    tail -20 "/tmp/tp-build-$1.log"; echo "构建失败：$1"; exit 1; }
  cp "$SRC/$1/dist/$2" "$DEST/$2"
  echo "   -> $DEST/$2"
}

if [ -f "$PHONE_TYCOON_LOCAL" ]; then
  cp -f "$PHONE_TYCOON_LOCAL" "$DEST/com.lkjhg.phonetycoon.debug.0.0.1.rpk"
  echo "手机大亨（本地）-> $DEST/com.lkjhg.phonetycoon.debug.0.0.1.rpk"
else
  echo "警告：本地手机大亨 rpk 不存在：$PHONE_TYCOON_LOCAL" >&2
fi

clone daymatter https://github.com/sf-yuzifu/daymatter quickapp
clone miban9p_tic https://github.com/lin945/miban9p_tic ""
clone bandpet https://github.com/lladlam/bandpet ""

build daymatter com.yzf.daymatter.debug.3.0.rpk
build miban9p_tic asia.bilibili.watch.mi9p.debug.1.0.2.rpk
build bandpet com.lladlam.bandpet.debug.0.4.4.rpk

echo
echo "产物："
ls -l "$DEST"/*.rpk
