# syntax=docker/dockerfile:1

# =============================================================================
# Aluer ServerUtility — 多阶段构建镜像
#
#   阶段 1（builder）：Gradle 8.14.3 + JDK 21 打包内嵌全部 Agent 产物的一体化 aluer-serverutility.jar
#   阶段 2（runtime）：eclipse-temurin JRE 21 以 SVC=1 服务模式运行（单产物，Agent 释放到 tools/）
#
#   构建：  docker build -t aluer/serverguard:6.0.0 .
#   运行：  docker run -e SVC=1 -p 8080:8080 -v aluer-data:/opt/serverguard/data \
#             -v aluer-server:/opt/serverguard/server aluer/serverguard:6.0.0
#   启动后从 docker logs 查看远程引擎地址与访问令牌，再在另一台机器的 Aluer 桌面端连接。
# =============================================================================

# ---------- 阶段 1：引擎与 Agent 打包 ----------
FROM gradle:8.14.3-jdk21 AS builder
WORKDIR /app
# 先复制构建配置，利用 Gradle 依赖缓存
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
# 复制多模块源码
COPY core ./core
COPY protocol ./protocol
COPY env-manager ./env-manager
COPY agent-acp ./agent-acp
COPY security ./security
COPY intelligence ./intelligence
COPY operations ./operations
COPY agent-common ./agent-common
COPY agent-plugin ./agent-plugin
COPY agent-fabric ./agent-fabric
COPY agent-forge ./agent-forge
COPY agent-neoforge ./agent-neoforge
COPY engine-server ./engine-server
COPY desktop ./desktop
RUN gradle :aluer:bootJar --no-daemon --console=plain

# ---------- 阶段 2：运行时 ----------
FROM eclipse-temurin:21-jre
LABEL org.opencontainers.image.title="Aluer ServerUtility" \
      org.opencontainers.image.description="Minecraft multi-platform server utility with desktop remote management" \
      org.opencontainers.image.version="6.0.0" \
      org.opencontainers.image.licenses="GPL-3.0"

WORKDIR /opt/serverguard
COPY --from=builder /app/engine-server/build/libs/aluer-serverutility.jar ./aluer-serverutility.jar

# 数据目录：
#   /opt/serverguard/data                —— 配置、状态、服务令牌、缓存与日志数据
#   /opt/serverguard/server              —— 受管 Minecraft 服务端实例目录
#   /opt/serverguard/reports             —— 攻击报告输出（report.dir）
#   /opt/serverguard/serverguard/plugins —— 第三方插件目录（plugin.directory）
#   引擎日志写入 /var/log/serverguard.log（logging.file.name）
RUN mkdir -p /opt/serverguard/data /opt/serverguard/server /opt/serverguard/reports /opt/serverguard/serverguard/plugins

# 服务模式：无头启动、监听 0.0.0.0、启用自托管并输出远程连接材料
ENV SVC=1

# 可选挂载点（说明性）：
#   /minecraft —— Agent 模式：挂载 Minecraft 服务端目录，供引擎自动注入 agent jar
#   /var/log   —— 持久化引擎日志

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "aluer-serverutility.jar"]
