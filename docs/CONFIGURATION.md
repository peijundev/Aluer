# 设置中心与全量配置

Aluer 的设置界面覆盖全部 `serverguard.*` / `aluer.*` 与常用引擎运行配置，不再需要手工猜测环境变量。

## 1. 配置文件与优先级

- 持久化位置：`<Aluer目录>/data/config/aluer.yml`（0600，原子写）。
- 启动时 `AluerDataBootstrap` 设置 `aluer.data.dir`，`application.yml` 通过
  `spring.config.import: optional:file:${aluer.data.dir}/config/aluer.yml` 加载；
  显式命令行参数/环境变量仍按 Spring Boot 规则优先，其次为设置中心持久化文件，最后为 `application.yml` 默认值。
- YAML 使用 kebab-case 规范属性名（例如 `serverguard.monitor.cpu-threshold: 91.0`），支持 `serverguard:`、`aluer:`、`server:`、`spring:` 顶层节点。
- 旧 `~/.aluer/{desktop-settings.json,onboarding.json,logging.json,selfhost.json,cache,envs,runtime}` 会在启动时自动复制到 `<Aluer目录>/data`（旧目录保留，确认后可删除）。

## 2. REST 接口

| 方法与路径 | 说明 |
|---|---|
| `GET /api/config` | 返回 `dataDir`、`configFile`、`restartRequiredKeys` 与 `groups[].fields[]` 全量字段（路径、标签、类型、当前值、是否密钥/已配置、需重启标记、枚举选项、环境变量别名） |
| `PUT /api/config` | 请求体支持 `{"changes": {"serverguard.monitor.cpuThreshold": 91}}`（点路径）或嵌套配置树；校验后深合并保存并尽可能实时应用，返回 `applied`、`restartRequired` 与最新快照 |

- 字段路径使用 `ServerGuardConfig` JavaBean 属性名（camelCase），同时接受/展示 kebab-case 的 `yamlPath`。
- 覆盖分组：`engine`（Web 端口/绑定地址/交互式 Shell/Verbose 日志/Aluer 目录/桌面 GUI 开关）、`minecraft`、`monitor`、`alert`、`ai`、`backup`、`schedule`、`chatFilter`、`security`（全部安全/反作弊/自愈子配置）、`dashboard`、`webhook`、`report`、`plugin`、`selfhost`、`announcement`、`afk`、`mode`。
- 类型与范围校验：布尔、整数、长整型、浮点、字符串、枚举、列表（JSON 数组）、JSON 对象；端口限制 1–65535（`server.port` 在内），内存限制 128–1048576 MB，数值字段拒绝非数字（如 `"abc"`），未知字段直接返回 400。
- 密钥字段（名称含 token/password/secret/apiKey/credential 等）：
  - `GET` 永不返回明文，仅返回 `secret=true` 与 `configured=true/false`；
  - `PUT` 中留空、`***` 或 `***CONFIGURED***` 表示保持原值；写入新值后登记到 `LogSecretRedactor`，日志与 SSE 自动脱敏。
- 需重启生效的字段（仅持久化、不立即修改当前运行会话）：`server.port`、`server.address`、`spring.shell.interactive.enabled`、`aluer.home`、`aluer.desktop.enabled`、`serverguard.dashboard.apiToken`、`serverguard.selfhost.statePath`、`serverguard.selfhost.serverDirDefault`、`serverguard.selfhost.paper.apiBaseUrl`、`serverguard.selfhost.preferredVersion`、`serverguard.selfhost.apiCacheSeconds`、`serverguard.plugin.directory`、`serverguard.report.dir`、`serverguard.minecraft.agentJarPath`、`serverguard.webhook.*`。
- 可实时生效示例：`serverguard.logging.verbose`（调用 `LogLevelService` 切换 DEBUG/TRACE 并持久化）、监控阈值（`ResourceMonitor` 直接读取配置 Bean）、AI/Hooks/安全模块开关（各服务共享配置 Bean）、`serverguard.selfhost.autoProvisionJava`、`serverguard.afk.enabled` 等。

## 3. 界面

- GUI **设置**页：保留客户端连接/主题/刷新/内嵌/自托管状态卡片；新增 **引擎全量配置** 区：左侧分组导航、搜索框、按类型渲染的动态表单（Switch / 文本 / 密码遮罩 / 下拉/切换枚举 / JSON 列表/对象）、需重启徽标、环境变量别名、保存/放弃更改、重启生效提示，并展示数据目录与配置文件路径。
- 桌面 GUI **设置**页与远程客户端均通过同一 `/api/config` 接口读写配置，服务模式远程连接后可直接管理远程引擎配置。
- 修改后保存失败会回滚内存树与已写入的运行期字段，避免半保存状态；文件写入采用临时文件 + 原子移动。

## 4. 仍有用的环境变量

设置中心已覆盖业务配置，但以下引导类变量仍可使用：
`ALUER_HOME` / `aluer.home`（Aluer 所在目录）、`ALUER_DATA_DIR` / `aluer.data.dir`（数据目录覆盖）、`SPRING_PROFILES_ACTIVE`、`SERVERGUARD_API_TOKEN`、`SERVERGUARD_SELFHOST_ENABLED`（server 模式开启自托管）、`SERVERGUARD_LOG_DIR`。这些变量在设置中心对应字段旁以 `ENV:` 标注显示。
