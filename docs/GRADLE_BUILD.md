# 构建与测试

本文档是构建命令的唯一维护位置。架构见 [架构说明](ARCHITECTURE.md)，开发约定见 [开发指南](DEVELOPER.md)。

## 工具链

- JDK 21：各模块通过 `java.toolchain` / `kotlin.jvmToolchain(21)` 固定。系统默认 Java 不是 21 时，先设置 `JAVA_HOME`。
- Gradle 8.14.3 Wrapper：使用仓库自带 `./gradlew`。
- 依赖仓库：`settings.gradle.kts` 优先使用阿里云镜像，Maven Central、Google、PaperMC、CodeMC 等官方仓库兜底。
- 版本目录：`gradle/libs.versions.toml` 管理 Kotlin、Compose Multiplatform、Spring Boot、Paper API、PacketEvents、kotlinx.serialization、kotlinx.coroutines、JUnit 等版本。

## 模块

`settings.gradle.kts` 当前声明 25 个 Gradle 模块：

| 分组 | 模块 |
|---|---|
| 公共与协议 | `:protocol`、`:core`、`:env-manager` |
| Agent | `:agent-common`、`:agent-plugin`、`:agent-fabric`、`:agent-forge`、`:agent-neoforge` |
| ACP 与智能 | `:agent-acp`、`:intelligence:ai`、`:intelligence:ml`、`:intelligence:kernel`、`:intelligence:hooks` |
| 安全 | `:security:anticheat`、`:security:network`、`:security:defense`、`:security:protection` |
| 运维 | `:operations:monitor`、`:operations:notify`、`:operations:console`、`:operations:cli`、`:operations:deploy`、`:operations:selfhost` |
| 应用与界面 | `:aluer`（源码目录 `engine-server/`）、`:desktop` |

职责说明见 [架构说明](ARCHITECTURE.md#模块职责)。四个 Agent 模块的产物内嵌在 `aluer-serverutility.jar`，不再单独发布或分发 Agent JAR。

## 常用命令

```bash
# 运行全部测试
./gradlew clean test --console=plain

# 运行单个模块或一组模块的测试
./gradlew :desktop:test --console=plain
./gradlew :aluer:test --console=plain
./gradlew :protocol:test :env-manager:test :agent-acp:test --console=plain
./gradlew :agent-common:test --console=plain

# 构建 Agent 模块
./gradlew :agent-plugin:jar :agent-fabric:remapJar :agent-forge:jar :agent-neoforge:jar

# 生成唯一发布产物 dist/aluer-serverutility.jar
./gradlew dist --console=plain

# 启动（自动选择一个 Profile）
./aluer
java -jar dist/aluer-serverutility.jar

# 显式指定 Profile
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
SVC=1 java -jar dist/aluer-serverutility.jar

# 开发调试
./gradlew :aluer:bootRun --args="--spring.profiles.active=dev,desktop"
```

系统默认 Java 不是 21 时：

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :desktop:test --console=plain
```

首次构建 Fabric、Forge、NeoForge 模块会下载对应工具链和 Minecraft 依赖，需要能访问上游仓库。网络受限时配置 Gradle 系统代理。

## 产物

- `dist/aluer-serverutility.jar`：唯一发布产物。包含 Spring Boot 引擎、Spring Shell、桌面端和 Bukkit/Fabric/Forge/NeoForge Agent。Agent 在启动或部署时释放到 `<AluerDir>/tools/`。
- 各模块 `build/libs/` 下的 JAR 是构建中间产物，不是发布包。
- 不再产出独立桌面安装包（Deb/Msi/Dmg）或独立可执行发行版。

模块构建细节：

- `:desktop` 是 Compose Multiplatform + Material 3 GUI 代码库，作为 `:aluer` 的运行时依赖打包。
- `:agent-plugin` 产出 Bukkit 系 Agent；`:agent-fabric`、`:agent-forge`、`:agent-neoforge` 产出对应模组。它们都复用 `:agent-common` 的协议客户端、配置和事件载荷。
- 根构建任务 `dist` 复制唯一产物到 `dist/`，并确保 Agent 清单与产物一起进入 JAR。

## 测试约定

- 修改代码前后运行相关模块测试；提交前运行 `./gradlew test`。
- 测试结果以实际输出为准，不在文档中固定测试总数。
- 桌面端纯函数测试位于 `desktop/src/test/`，不依赖图形环境；界面视觉效果需要启动应用检查，见 [桌面端](DESKTOP_CLIENT.md)。
- IDE 运行配置位于 `.idea/runConfigurations/`；需要新增或修改调试配置时同步更新本文件或开发指南中的说明。
