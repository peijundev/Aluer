# syntax=docker/dockerfile:1

# =============================================================================
# Aluer ServerUtility — 多阶段构建镜像
#
#   阶段 1（web-console）：Node 20 构建 Material 3 Web 控制台，产物输出到 engine-server 静态资源目录
#   阶段 2（builder）    ：Gradle 8.14.3 + JDK 21 打包引擎 fat jar 与独立 Agent 插件 JAR
#   阶段 3（runtime）    ：eclipse-temurin JRE 21 运行
#
#   构建：  docker build -t aluer/serverguard:5.2.0 .
#   运行：  docker run -p 8080:8080 aluer/serverguard:5.2.0
# =============================================================================

# ---------- 阶段 1：Web 控制台构建 ----------
FROM node:20-alpine AS web-console
WORKDIR /app/web-console
# 先复制依赖清单，利用 Docker 层缓存
COPY web-console/package.json web-console/package-lock.json ./
RUN npm ci
# 复制前端源码并构建；vite.config.js 的 outDir 指向 ../engine-server/src/main/resources/static
COPY web-console/ ./
RUN npm run build

# ---------- 阶段 2：引擎与 Agent 打包 ----------
FROM gradle:8.14.3-jdk21 AS builder
WORKDIR /app
# 先复制构建配置，利用 Gradle 依赖缓存
COPY settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
# 复制多模块源码
COPY core ./core
COPY protocol ./protocol
COPY env-manager ./env-manager
COPY agent-acp ./agent-acp
COPY security ./security
COPY intelligence ./intelligence
COPY operations ./operations
COPY agent-plugin ./agent-plugin
COPY engine-server ./engine-server
COPY desktop ./desktop
# 使用阶段 1 产出的 Web 控制台静态资源覆盖引擎资源目录
COPY --from=web-console /app/engine-server/src/main/resources/static ./engine-server/src/main/resources/static
RUN gradle :engine-server:bootJar :agent-plugin:jar --no-daemon --console=plain

# ---------- 阶段 3：运行时 ----------
FROM eclipse-temurin:21-jre
LABEL org.opencontainers.image.title="Aluer ServerUtility" \
      org.opencontainers.image.description="AI-powered Minecraft multi-platform Server Protection System" \
      org.opencontainers.image.version="5.2.0" \
      org.opencontainers.image.licenses="GPL-3.0"

WORKDIR /opt/serverguard
COPY --from=builder /app/engine-server/build/libs/aluer-serverutility.jar ./aluer-serverutility.jar
COPY --from=builder /app/agent-plugin/build/libs/aluer-serverutility-agent-bukkit.jar ./agents/bukkit/aluer-serverutility-agent-bukkit.jar
# 旧产物名兼容副本
RUN cp ./aluer-serverutility.jar ./serverguard.jar && cp ./agents/bukkit/aluer-serverutility-agent-bukkit.jar ./serverguard-agent.jar

# 数据目录：
#   /opt/serverguard/reports             —— 攻击报告输出（report.dir）
#   /opt/serverguard/serverguard/plugins —— 第三方插件目录（plugin.directory）
#   引擎日志写入 /var/log/serverguard.log（logging.file.name）
RUN mkdir -p /opt/serverguard/reports /opt/serverguard/serverguard/plugins

# 可选挂载点（说明性）：
#   /minecraft —— Agent 模式：挂载 Minecraft 服务端目录，供引擎自动注入 agent jar
#   /var/log   —— 持久化引擎日志

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "aluer-serverutility.jar", "--spring.profiles.active=server"]
