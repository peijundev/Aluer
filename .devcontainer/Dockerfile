# =============================================================================
# Aluer ServerUtility — VS Code Dev Container / GitHub Codespaces 开发镜像
#
#   与 CI（.github/workflows/ci.yml）及生产构建阶段（根目录 Dockerfile）对齐：
#     - JDK 21（Eclipse Temurin）
#     - Gradle 8.14.3（通过项目 gradlew Wrapper 下载，镜像内预置 Gradle 便于初始化）
#     - Node.js 20（Web 控制台 React/Vite 构建）
#
#   以 root 运行（gradle 镜像默认用户），便于 Dev Containers 环境稳定启动。
#   本镜像仅用于「开发环境」；生产运行镜像见仓库根目录 Dockerfile。
# =============================================================================
FROM gradle:8.14.3-jdk21

# 开发常用工具 + Node.js 20（Web 控制台 React/Vite 构建）
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
        ca-certificates curl gnupg git \
 && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
 && apt-get install -y --no-install-recommends nodejs \
 && rm -rf /var/lib/apt/lists/*
