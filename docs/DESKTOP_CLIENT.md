# Aluer ServerGuard Desktop 客户端说明

## 1. 概述

桌面客户端位于 `desktop/`（Gradle 模块 `:desktop`），基于 Compose Multiplatform Desktop 与 Material 3 设计语言实现。它作为本地主运维客户端，通过 HTTP/SSE 连接任意 ServerGuard 引擎，或以内嵌模式拉起本机 `serverguard.jar`；Web 控制台（`web-console/`）继续用于远程访问与容器部署场景。两端共享同一份 Material 3 设计令牌（`config/design-tokens/material3.json`）与后端 API。

## 2. 构建与运行

```bash
# 运行（需要图形显示环境）
./gradlew :desktop:run --console=plain

# 运行全部桌面端非 GUI 单元测试
./gradlew :desktop:test --console=plain

# 针对当前操作系统打包安装包（Linux Deb / Windows Msi / macOS Dmg）
./gradlew :desktop:packageDistributionForCurrentOS --console=plain

# 仅 Linux deb（本次已验证产出 aluer-desktop_5.2.0_amd64.deb）
./gradlew :desktop:packageDeb --console=plain
```

命令行参数（空格或 `=` 写法均可）：

| 参数 | 说明 |
|---|---|
| `--engine-url <url>` | 引擎地址（默认 `http://127.0.0.1:8080`） |
| `--token <token>` | 访问令牌，作为 `Authorization: Bearer <token>` 发送 |
| `--embedded` | 启动本机内嵌引擎模式 |
| `--engine-jar <path>` | 内嵌模式使用的 `serverguard.jar` 路径 |
| `--port <port>` | 内嵌模式监听端口；`0` 或端口占用时自动探测空闲端口 |

内嵌模式行为：定位 `serverguard.jar`（显式路径 → 工作目录 → 当前目录 → 向上查找 `engine-server/build/libs/serverguard.jar` / `build/libs/serverguard.jar` → `~/.aluer/serverguard.jar`），探测空闲端口后以 `java -jar serverguard.jar --server.port=<port> --server.address=127.0.0.1` 启动子进程，轮询 `/api/health` 就绪后自动连接；停止或退出应用（含 JVM 关闭钩子）时回收子进程。

设置保存在 `~/.aluer/desktop-settings.json`（POSIX 0600，原子写入）；令牌只存在于内存与该文件，不写入日志或错误信息。

## 3. 页面与功能

- **总览**：KPI（TPS/在线玩家/CPU/内存/连接/风险分）、Mirage Shield 面板（四模式切换，SHELTER 二次确认并必填原因）、内存历史 Canvas 趋势、服务端与内核状态、`/api/health` 健康组件、审计摘要、快捷操作（备份、Mirage/Shelter、白名单、IP 隔离）。
- **Agents**：`/api/agents` 统一列表、详情与事件轨迹（`/api/agents/{id}/events`）、白名单命令下发（BAN_IP/BAN_PLAYER/KICK/CLEAR_LAG/SET_SPAWN_RATE/ENABLE_WHITELIST/DISABLE_WHITELIST/BROADCAST/SAVE_ALL/EXECUTE）。
- **ACP**：Environment Profile 列表/详情、ACP Agent 列表与启停、Prompt 工作台（回复文本、stopReason、sessionId、事件数、工具调用数）。
- **Hooks**：定义列表、新建/编辑/删除（触发点、绑定 Agent、提示模板、策略阈值与超时/冷却/并发）、测试运行与运行历史。
- **环境**：Profile 脱敏列表与详情、JSON 编辑校验/保存/新建模板/删除。
- **模块 / 网络 / 审计**：模块信号卡片；风险 IP、IP 画像查询、隔离/释放、网络事件；审计分类过滤。
- **设置**：引擎地址、令牌（遮罩显示）、自动刷新间隔、主题、连接测试、内嵌引擎 JAR/工作目录/端口配置与启停。

## 4. 数据与测试

- 数据层：`EngineApiClient`（JDK HttpClient，GET/POST/PUT/DELETE，15s 超时，错误归一化，可选 Bearer 令牌）与 `OverviewStreamClient`（SSE 增量解析、指数退避重连、SSE 存活时暂停轮询、断线补偿刷新）。
- 单元测试 86 项（无图形环境可运行）：HTTP 客户端、SSE 解析与退避、模型 JSON 解析、内嵌进程管理与参数解析、设置持久化、状态流、格式化与主题令牌映射。
