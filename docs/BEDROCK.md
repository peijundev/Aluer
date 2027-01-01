# 基岩版（Bedrock Edition）部署与托管

JE（Java Edition）与 BE（Bedrock Edition）是两套互不兼容的体系：平台枚举、版本目录、配置格式、插件模型与运行时都分开处理。基岩版目标每一个都是独立 Gradle 模块，不共用 JE 的 Paper/Java 假设。

## 1. 部署入口与向导

- 首次启动和服务器页“新建实例”都进入同一个部署向导外壳。
- 向导首屏提供 **Java Edition（JE）** 与 **Bedrock Edition（BE）** 两个主入口；JE 保留原有平台/版本/运行时流程，BE 进入独立目标列表。
- “新建实例”整屏打开向导，不再弹出简化表单；新增实例不会修改首次启动 onboarding 状态，取消会回滚尚未完成的实例。
- 每个目标卡片显示后端模块实时检测的系统兼容性：`可用`、`需准备运行时`、`实验性`、`不兼容`，并给出原因。

## 2. 目标模块

| 模块 | 角色 | 运行时 | 能力声明（摘要） | 说明 |
|---|---|---|---|---|
| `operations:bedrock:bds` | 服务端 | 无（原生 x86_64 Linux/Windows） | 生命周期、控制台、日志、配置、网络保护 | 官方 BDS；无 RCON、插件/Mod、Agent、Geyser；无 `eula.txt`，但部署前需确认许可 |
| `operations:bedrock:endstone` | 服务端 | Python 3.11–3.15 | 生命周期、控制台、日志、配置、网络保护、插件（`.whl`/`.so`/`.dll`） | 每个实例独立 `.venv`，固定安装 `endstone==0.11.18`，对齐 BDS 1.26.71；无 RCON |
| `operations:bedrock:nukkit` | 服务端 | Java 21 | 生命周期、控制台、日志、配置、网络保护、插件（`.jar`） | 当前分支为 PowerNukkitX 3.0.8；该版本未实现 RCON 服务，不声明 RCON；其他 Nukkit 分支不继承本模块能力 |
| `operations:bedrock:endlink` | 代理 | Java 17 | 生命周期、控制台、日志、配置、代理后端 | 不声明世界、后端插件、RCON 等；强制提示后端离线与隔离要求、NetherNet 端口 |
| `operations:bedrock:levilamina` | 服务端（加载器） | lip 0.50.0（Linux 另需 Wine） | 生命周期、控制台、日志、配置、网络保护、Mods | 仅加载 Windows BDS；26.60.14 ↔ BDS 1.26.60；Linux 通过 Wine 属实验性 |
| `operations:bedrock:pocketmine` | 服务端（遗留） | PHP 8.1–8.4（PMMP 扩展） | 生命周期、控制台、日志、配置、网络保护、插件（`.phar`） | 已归档 EOL，最后版本 5.44.3 仅支持 Bedrock 1.26.30 |

共享契约位于 `operations:bedrock:common`：`BedrockTargetModule`、能力清单、兼容性报告、`RuntimeProvisioner`、`SourceBuildRecipe`、安全归档/下载工具与 `BedrockProcessManager`（stdin 控制台、就绪正则、优雅停止）。后端 `engine-server` 只做注册、编排、进程/RCON/配置/插件路由，不写按目标分叉的业务逻辑。

## 3. 运行时获取

BE 目标不把运行时路径写死，支持三种来源（由目标模块声明允许哪些）：

- **SYSTEM**：探测本机运行时并校验版本、位数、架构与扩展。
  - Python：3.11–3.15、64 位、x86_64；每个实例基于它创建独立 venv。
  - PHP：64 位 8.1–8.4，必须带 `pmmpthread`、`chunkutils2`、`encoding`、`leveldb`、`libdeflate`、`igbinary`、`morton`、`yaml` 等 PocketMine 必需扩展。
  - Java：按目标要求最低版本（Nukkit 21 / Endlink 17），其余复用 JE 的 Java 探测与 Temurin 托管能力。
  - lip：系统 `lip` 或受管下载。
- **MANAGED**：从固定上游下载并校验摘要后解压到 `<AluerDir>/data/runtimes/<runtime>/<version>/<os>-<arch>/`，全局缓存，按 runtime+版本+平台加文件锁避免并发重复下载；实例只保存所选运行时的种类、路径、版本与来源。
- **SOURCE_BUILD**：执行 Aluer 代码库内的版本化受信配方，显示构建依赖、流式日志、进度、取消与失败清理。
  - Python：下载并校验 CPython 3.12.7 源码包，以 `--enable-shared` 编译安装。
  - PocketMine PHP：固定提交的 PMMP PHP-Binaries `compile.sh`（先校验 SHA-256），编译 PHP 8.2 与专用扩展。
  - 平台不支持或构建依赖缺失时明确返回原因，不冒充可用。

## 4. 能力驱动 UI

`GET /api/deployment/targets?edition=BEDROCK` 返回每个目标的能力清单与兼容性；桌面端服务器详情只渲染清单声明为可用的模块：

- BDS：基础托管（启动/停止/重启、stdin 控制台、日志、配置）与网络保护；不出现 RCON、Agent、插件/Mod、Geyser、反作弊或“未连接”占位。
- Endstone：额外显示插件目录（`bedrock_server/plugins/`，`.whl`/`.so`/`.dll`）。
- PowerNukkitX：额外显示插件目录；3.0.8 未实现 RCON，因此不显示 RCON 状态。
- LeviLamina：额外显示 `mods/`。
- PocketMine-MP：额外显示 `.phar` 插件并标注 EOL。
- Endlink：额外显示代理后端说明，不显示世界/后端插件/RCON。

## 5. API 摘要

- `GET /api/deployment/targets?edition=BEDROCK|JAVA`
- `GET /api/deployment/runtimes?target=BDS|ENDSTONE|NUKKIT|ENDLINK|LEVILAMINA|POCKETMINE`
- `POST /api/deployment/runtimes/prepare`（异步任务：下载/编译运行时）
- `POST /api/deployment/instances`（异步部署：解析运行时 → 安装 → 配置 → 可选启动）
- `GET /api/deployment/tasks/{id}`、`POST /api/deployment/tasks/{id}/cancel`
- 实例列表/启停/控制台/配置/插件沿用 `/api/server/instances/{id}/...`，按实例所属体系自动路由到 BE 服务。
- BE 实例持久化在 `<AluerDir>/data/state/bedrock-instances.json`（0600 原子写），与 JE 的 `instances.json` 分离；旧 JE JSON 反序列化后仍为 `edition=JAVA`。
