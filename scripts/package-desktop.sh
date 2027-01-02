#!/usr/bin/env bash
# 桌面原生包一键打包脚本（供 IDE 运行配置调用）。
#
# 行为：
#   1. 校验目标平台与当前宿主一致（jpackage 不支持跨平台打包）；
#   2. 自动切换到 PlatformBuild 分支，打包完成后（无论成功失败）切回原分支；
#   3. 将安装包/便携包复制到仓库根 dist/ 目录。
#
# 用法：scripts/package-desktop.sh <linux|windows|macos>

set -euo pipefail

TARGET="${1:-}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

case "$TARGET" in
  linux|windows|macos) ;;
  *)
    echo "用法: $0 <linux|windows|macos>" >&2
    exit 2
    ;;
esac


java_major() {
  "$1/bin/java" -version 2>&1 | awk -F'"' '/version/ {print $2}' | cut -d. -f1
}

ensure_java21() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ] && [ "$(java_major "$JAVA_HOME")" = "21" ]; then
    return 0
  fi
  if [ -x /usr/libexec/java_home ]; then
    local mac_home
    mac_home="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    if [ -n "$mac_home" ] && [ -x "$mac_home/bin/java" ] && [ "$(java_major "$mac_home")" = "21" ]; then
      export JAVA_HOME="$mac_home"
      echo "[desktop] 使用 JDK 21: ${JAVA_HOME}"
      return 0
    fi
  fi
  local candidate
  for candidate in \
    /usr/lib/jvm/java-21-openjdk \
    /usr/lib/jvm/java-21-openjdk-amd64 \
    /usr/lib/jvm/temurin-21-jdk-amd64 \
    /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home; do
    if [ -x "$candidate/bin/java" ] && [ "$(java_major "$candidate")" = "21" ]; then
      export JAVA_HOME="$candidate"
      echo "[desktop] 使用 JDK 21: ${JAVA_HOME}"
      return 0
    fi
  done
  local path_java
  path_java="$(command -v java || true)"
  if [ -n "$path_java" ] && [ -x "$path_java" ]; then
    local path_home
    path_home="$(cd "$(dirname "$path_java")/.." && pwd)"
    if [ "$(java_major "$path_home")" = "21" ]; then
      export JAVA_HOME="$path_home"
      echo "[desktop] 使用 JDK 21: ${JAVA_HOME}"
      return 0
    fi
  fi
  echo "[desktop] 未找到 JDK 21；请设置 JAVA_HOME 指向 JDK 21 后重试（Gradle 8.14 + Kotlin 需要 JDK 21）。" >&2
  exit 1
}

detect_host_os() {
  case "$(uname -s 2>/dev/null || echo unknown)" in
    Linux*) echo "linux" ;;
    Darwin*) echo "macos" ;;
    MINGW*|MSYS*|CYGWIN*) echo "windows" ;;
    *) echo "unknown" ;;
  esac
}

HOST_OS="$(detect_host_os)"
if [ "$HOST_OS" != "$TARGET" ]; then
  echo "[desktop] jpackage 不支持跨平台打包：当前宿主为 ${HOST_OS}，目标平台为 ${TARGET}。" >&2
  echo "[desktop] 请在对应的 ${TARGET} 机器上运行该 IDE 配置。" >&2
  exit 1
fi

ensure_java21

ORIGINAL_BRANCH="$(git symbolic-ref --short -q HEAD || true)"
if [ -z "$ORIGINAL_BRANCH" ]; then
  echo "[desktop] 当前处于 detached HEAD，无法自动切换分支。" >&2
  exit 1
fi

SWITCHED=0
TEMP_AGENTS_DIR=""

cleanup() {
  local code=$?
  if [ "$SWITCHED" -eq 1 ]; then
    echo "[desktop] 切回原分支: ${ORIGINAL_BRANCH}"
    git switch "$ORIGINAL_BRANCH" || true
  fi
  if [ -n "$TEMP_AGENTS_DIR" ] && [ -d "$TEMP_AGENTS_DIR" ]; then
    rm -rf "$TEMP_AGENTS_DIR"
  fi
  exit "$code"
}
trap cleanup EXIT

if [ "$ORIGINAL_BRANCH" != "PlatformBuild" ]; then
  if git show-ref --verify --quiet refs/heads/PlatformBuild; then
    echo "[desktop] 切换到 PlatformBuild 分支"
    git switch PlatformBuild
  else
    echo "[desktop] 本地不存在 PlatformBuild，已从 ${ORIGINAL_BRANCH} 创建"
    git switch -c PlatformBuild
  fi
  SWITCHED=1
fi

CURRENT_BRANCH="$(git branch --show-current)"
if [ "$CURRENT_BRANCH" != "PlatformBuild" ]; then
  echo "[desktop] 无法切换到 PlatformBuild（当前: ${CURRENT_BRANCH}）" >&2
  exit 1
fi
echo "[desktop] 当前分支: ${CURRENT_BRANCH} ($(git rev-parse --short HEAD))"

if git rev-parse --verify main >/dev/null 2>&1 && ! git merge-base --is-ancestor main HEAD; then
  echo "[desktop] 提示: PlatformBuild 尚未包含最新 main；如需打包主分支最新代码，请先将 main 合并进 PlatformBuild。"
fi

case "$TARGET" in
  linux)
    ./gradlew :desktop-app:createDistributable :desktop-app:packageDeb :desktop-app:packageRpm --console=plain
    ;;
  windows)
    if [ -x ./gradlew ]; then
      ./gradlew :desktop-app:createDistributable :desktop-app:packageMsi --console=plain
    else
      sh ./gradlew :desktop-app:createDistributable :desktop-app:packageMsi --console=plain
    fi
    ;;
  macos)
    GRADLE_ARGS=(:desktop-app:createDistributable :desktop-app:packageDmg --console=plain)
    # 本地 macOS 打包时复用已有服务端 JAR 中的 Agent，避免 ForgeGradle 在 macOS 上配置失败。
    if [ -f "$ROOT_DIR/dist/aluer-serverutility.jar" ] && command -v unzip >/dev/null 2>&1; then
      TEMP_AGENTS_DIR="$(mktemp -d "${TMPDIR:-/tmp}/aluer-agents.XXXXXX")"
      if unzip -q "$ROOT_DIR/dist/aluer-serverutility.jar" 'BOOT-INF/classes/aluer/tools/*.jar' -d "$TEMP_AGENTS_DIR"; then
        mkdir -p "$TEMP_AGENTS_DIR/flat"
        cp "$TEMP_AGENTS_DIR"/BOOT-INF/classes/aluer/tools/*.jar "$TEMP_AGENTS_DIR/flat/"
        GRADLE_ARGS+=(--configure-on-demand "-Paluer.prebuiltAgentsDir=$TEMP_AGENTS_DIR/flat")
        echo "[desktop] 复用 dist/aluer-serverutility.jar 中的预构建 Agent"
      else
        echo "[desktop] 未能从 dist JAR 提取 Agent，将按常规构建 Agent"
      fi
    else
      echo "[desktop] 未找到 dist/aluer-serverutility.jar，将按常规构建 Agent（macOS 上需要 ForgeGradle 可用）"
    fi
    ./gradlew "${GRADLE_ARGS[@]}"
    ;;
esac

if [ "$TARGET" = "linux" ]; then
  ./scripts/build-appimage.sh "$ROOT_DIR/dist"
fi

VERSION="$(sed -n 's/^[[:space:]]*version = "\([^"]*\)"/\1/p' build.gradle.kts | head -n 1)"
if [ -z "$VERSION" ]; then
  echo "[desktop] 无法从 build.gradle.kts 解析版本号" >&2
  exit 1
fi

ARCH="$(uname -m)"
case "$ARCH" in
  x86_64|amd64) ARCH_NAME="x64" ;;
  aarch64|arm64) ARCH_NAME="arm64" ;;
  *) ARCH_NAME="$ARCH" ;;
esac
PLATFORM_NAME="${TARGET}-${ARCH_NAME}"

APP_ROOT="$ROOT_DIR/desktop-app/build/compose/binaries/main"
DEST="$ROOT_DIR/dist"
mkdir -p "$DEST"

case "$TARGET" in
  linux)
    DEB="$(find "$APP_ROOT/deb" -maxdepth 1 -name '*.deb' -print -quit)"
    RPM="$(find "$APP_ROOT/rpm" -maxdepth 1 -name '*.rpm' -print -quit)"
    [ -n "$DEB" ] || { echo "[desktop] 未找到 DEB 安装包" >&2; exit 1; }
    [ -n "$RPM" ] || { echo "[desktop] 未找到 RPM 安装包" >&2; exit 1; }
    cp -f "$DEB" "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}.deb"
    cp -f "$RPM" "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}.rpm"
    [ -d "$APP_ROOT/app/Aluer" ] && tar -C "$APP_ROOT/app" -czf "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}-portable.tar.gz" Aluer
    ;;
  windows)
    MSI="$(find "$APP_ROOT/msi" -maxdepth 1 -name '*.msi' -print -quit)"
    [ -n "$MSI" ] || { echo "[desktop] 未找到 MSI 安装包" >&2; exit 1; }
    cp -f "$MSI" "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}.msi"
    if [ -d "$APP_ROOT/app/Aluer" ] && command -v powershell.exe >/dev/null 2>&1 && command -v cygpath >/dev/null 2>&1; then
      WIN_APP="$(cygpath -w "$APP_ROOT/app/Aluer")"
      WIN_PORTABLE="$(cygpath -w "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}-portable.zip")"
      powershell.exe -NoProfile -Command "Compress-Archive -Path '$WIN_APP' -DestinationPath '$WIN_PORTABLE' -Force"
    fi
    ;;
  macos)
    DMG="$(find "$APP_ROOT/dmg" -maxdepth 1 -name '*.dmg' -print -quit)"
    [ -n "$DMG" ] || { echo "[desktop] 未找到 DMG 安装包" >&2; exit 1; }
    cp -f "$DMG" "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}.dmg"
    if [ -d "$APP_ROOT/app/Aluer.app" ]; then
      (cd "$APP_ROOT/app" && zip -qry "$DEST/Aluer-${VERSION}-${PLATFORM_NAME}-portable.zip" Aluer.app)
    fi
    ;;
esac

echo "[desktop] 打包完成，产物位于 ${DEST}:"
for artifact in "$DEST"/Aluer-"${VERSION}"-"${PLATFORM_NAME}"*; do
  [ -f "$artifact" ] && echo "  $(basename "$artifact")"
done
