#!/usr/bin/env bash
# 将 jpackage app-image 打包为 Linux AppImage（纯 runtime + squashfs，不依赖 FUSE 运行 appimagetool）。
#
# 用法：scripts/build-appimage.sh [输出目录，默认 dist]
# 环境变量：
#   APPIMAGE_RUNTIME=/path/to/runtime-x86_64  复用本地 AppImage type2 runtime
#   APP_IMAGE_DIR=/path/to/app/Aluer          指定 jpackage app-image 目录

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [ "$(uname -s)" != "Linux" ]; then
  echo "[appimage] 只能在 Linux 上构建 AppImage" >&2
  exit 1
fi
if ! command -v mksquashfs >/dev/null 2>&1; then
  echo "[appimage] 缺少 mksquashfs，请安装 squashfs-tools" >&2
  exit 1
fi

VERSION="$(sed -n 's/^[[:space:]]*version = "\([^"]*\)"/\1/p' build.gradle.kts | head -n 1)"
if [ -z "$VERSION" ]; then
  echo "[appimage] 无法从 build.gradle.kts 解析版本号" >&2
  exit 1
fi

MACHINE="$(uname -m)"
case "$MACHINE" in
  x86_64|amd64)
    RUNTIME_ARCH="x86_64"
    ARCH_NAME="x64"
    ;;
  aarch64|arm64)
    RUNTIME_ARCH="aarch64"
    ARCH_NAME="arm64"
    ;;
  *)
    echo "[appimage] 不支持的架构: ${MACHINE}" >&2
    exit 1
    ;;
esac

APP_SRC="${APP_IMAGE_DIR:-$ROOT_DIR/desktop-app/build/compose/binaries/main/app/Aluer}"
if [ ! -x "$APP_SRC/bin/Aluer" ]; then
  echo "[appimage] 未找到 jpackage app-image：${APP_SRC}/bin/Aluer" >&2
  echo "[appimage] 请先运行 ./gradlew :desktop-app:createDistributable" >&2
  exit 1
fi

OUT_DIR="${1:-${OUTPUT_DIR:-$ROOT_DIR/dist}}"
mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"

RUNTIME_DIR="$ROOT_DIR/desktop-app/build/tools"
mkdir -p "$RUNTIME_DIR"
RUNTIME_FILE="${APPIMAGE_RUNTIME:-$RUNTIME_DIR/type2-runtime-${RUNTIME_ARCH}}"
if [ ! -s "$RUNTIME_FILE" ]; then
  URL="https://github.com/AppImage/type2-runtime/releases/download/continuous/runtime-${RUNTIME_ARCH}"
  echo "[appimage] 下载 AppImage type2 runtime: ${URL}"
  TMP_RUNTIME="${RUNTIME_FILE}.part"
  curl -fSL --retry 3 --retry-delay 3 --connect-timeout 20 --max-time 180 "$URL" -o "$TMP_RUNTIME"
  mv "$TMP_RUNTIME" "$RUNTIME_FILE"
fi
chmod +x "$RUNTIME_FILE"

WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/aluer-appimage.XXXXXX")"
cleanup() {
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

APPDIR="$WORK_DIR/Aluer.AppDir"
mkdir -p "$APPDIR"
cp -a "$APP_SRC"/. "$APPDIR"/
if [ -f "$ROOT_DIR/LICENSE" ]; then
  cp -f "$ROOT_DIR/LICENSE" "$APPDIR/LICENSE"
fi

cat > "$APPDIR/AppRun" <<'EOF'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
exec "$HERE/bin/Aluer" "$@"
EOF
chmod +x "$APPDIR/AppRun"

cat > "$APPDIR/aluer.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Aluer ServerUtility
Comment=Deploy and manage Minecraft servers
Exec=aluer
Icon=aluer
Terminal=false
Categories=Development;Utility;
StartupWMClass=Aluer
X-AppImage-Version=${VERSION}
EOF

ICON_SRC="$ROOT_DIR/desktop-app/icons/aluer.png"
if [ -f "$ICON_SRC" ]; then
  cp -f "$ICON_SRC" "$APPDIR/aluer.png"
  cp -f "$ICON_SRC" "$APPDIR/.DirIcon"
  mkdir -p "$APPDIR/usr/share/icons/hicolor/512x512/apps"
  cp -f "$ICON_SRC" "$APPDIR/usr/share/icons/hicolor/512x512/apps/aluer.png"
fi

SQUASHFS="$WORK_DIR/aluer.squashfs"
mksquashfs "$APPDIR" "$SQUASHFS" -root-owned -noappend -comp gzip -quiet

OUT_FILE="$OUT_DIR/Aluer-${VERSION}-linux-${ARCH_NAME}.AppImage"
TMP_OUT="${OUT_FILE}.part"
cat "$RUNTIME_FILE" "$SQUASHFS" > "$TMP_OUT"
chmod +x "$TMP_OUT"
mv -f "$TMP_OUT" "$OUT_FILE"

echo "[appimage] 已生成: ${OUT_FILE} ($(du -h "$OUT_FILE" | cut -f1))"
