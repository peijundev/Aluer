#!/usr/bin/env bash
# =============================================================================
# Aluer ServerUtility — Dev Container 首次启动脚本（postCreateCommand）
#
#   由 devcontainer.json 在容器创建完成后执行。
#   负责：安装 Web 控制台依赖（React + Vite）、输出环境与常用命令提示。
# =============================================================================
set -euo pipefail

echo "==> 安装 Web 控制台依赖（web-console/）"
cd web-console
npm ci
cd ..

echo ""
echo "=============================================================="
echo "  Aluer ServerUtility 开发环境已就绪"
echo "=============================================================="
echo "  Java    $(java -version 2>&1 | head -1)"
echo "  Gradle  $(./gradlew --version | grep '^Gradle' | head -1)"
echo "  Node    $(node -v) / npm $(npm -v)"
echo ""
echo "  常用命令："
echo "    全量测试            ./gradlew clean test"
echo "    打包引擎与 Agent    ./gradlew :engine-server:bootJar :agent-plugin:jar"
echo "    桌面客户端运行      ./gradlew :desktop:run"
echo "    Web 控制台开发      cd web-console && npm run dev   (http://localhost:4173)"
echo "    Web 控制台构建      cd web-console && npm run build (产物写入 engine-server/src/main/resources/static)"
echo "=============================================================="
