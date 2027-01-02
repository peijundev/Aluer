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
| 应用与界面 | `:aluer`（源码目录 `engine-server/`）、`:desktop`、`:desktop-app` |

职责说明见 [架构说明](ARCHITECTURE.md#模块职责)。四个 Agent 模块的产物内嵌在 `aluer-serverutility.jar`，不再单独发布或分发 Agent JAR。

## 常用命令

```bash
# 运行全部测试
./gradlew clean test --console=plain

# 运行单个模块或一组模块的测试
./gradlew :desktop:test :desktop-app:test --console=plain
./gradlew :protocol:test --console=plain
./gradlew :aluer:test --console=plain
./gradlew :env-manager:test :agent-acp:test --console=plain
./gradlew :agent-common:test --console=plain

# 构建 Agent 模块
./gradlew :agent-plugin:jar :agent-fabric:remapJar :agent-forge:jar :agent-neoforge:jar

# 生成服务端 / CLI 单 JAR：dist/aluer-serverutility.jar
./gradlew dist --console=plain

# 生成当前平台桌面 app-image 与安装包（首次会下载并校验 JBR 21.0.13.1）
./gradlew :desktop-app:createDistributable --console=plain
./gradlew :desktop-app:packageDeb :desktop-app:packageRpm --console=plain   # Linux
./scripts/build-appimage.sh                                                    # Linux AppImage
./gradlew :desktop-app:packageMsi --console=plain                          # Windows
./gradlew :desktop-app:packageDmg --console=plain                          # macOS

# 离线/复用本机 JBR SDK（跳过下载）
JBR_HOME=/path/to/jbrsdk-21.0.13.1 ./gradlew :desktop-app:createDistributable --console=plain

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

- `dist/aluer-serverutility.jar`：服务端 / CLI 发布产物。包含 Spring Boot 引擎、Spring Shell、桌面端和 Bukkit/Fabric/Forge/NeoForge Agent，要求系统 JDK 21。Agent 在启动或部署时释放到 `<AluerDir>/tools/`。
- `desktop-app/build/compose/binaries/main/`：桌面原生分发产物（`app/`、`deb/`、`rpm/`、`msi/`、`dmg/`），内置 JBR 21.0.13.1；Linux 另由 `scripts/build-appimage.sh` 生成 `dist/Aluer-<版本>-linux-<arch>.AppImage`。
- 各模块 `build/libs/` 下的 JAR 是构建中间产物，不是发布包。

模块构建细节：

- `:desktop` 是 Compose Multiplatform + Material 3 GUI 代码库，作为 `:aluer` 的运行时依赖打包。
- `:desktop-app` 是桌面原生分发模块：通过普通类路径启动 `ServerGuardApplication`，由 Compose `nativeDistributions`（jpackage + jlink）生成 app-image 与安装包；它负责 JBR 下载/校验、平台图标、许可资源与单实例入口。
- `:agent-plugin` 产出 Bukkit 系 Agent；`:agent-fabric`、`:agent-forge`、`:agent-neoforge` 产出对应模组。它们都复用 `:agent-common` 的协议客户端、配置和事件载荷。
- 根构建任务 `dist` 复制服务端单 JAR 到 `dist/`，并确保 Agent 清单与产物一起进入 JAR；`:aluer` 的普通 JAR 也包含同一份 `aluer/tools/*` 资源，供桌面包类路径使用。

### 桌面分发与发布自动化

- JBR 使用官方 `jbrsdk-21.0.13.1-<platform>-b1163.136`，每个平台在 `desktop-app/build.gradle.kts` 固定 SHA-512；应用运行时不会下载 JBR。
- jpackage 不支持跨平台编译，`.github/workflows/release.yml` 在 Linux/Windows/macOS（arm64、x64）runner 上分别构建，并把 `aluer-serverutility.jar`、三端安装包、便携包与 `SHA256SUMS` 上传到 GitHub Release。
- 公开分发前仍需在 workflow 中配置 macOS Developer ID 签名/公证与 Windows Authenticode 签名；当前工作流生成未签名安装包，仅用于内部验证。
- `scripts/build-appimage.sh` 使用 AppImage type2 runtime + `mksquashfs` 生成 AppImage（无需 FUSE 运行 appimagetool，依赖 `squashfs-tools`）；Arch Linux 安装包脚本位于 `packaging/arch/PKGBUILD`，`makepkg -si` 可直接构建。
- 根任务 `generateAboutCatalog` 从 `desktop/about/manifest.json` 与 `dist` JAR 生成关于页组件目录；`validateAboutCatalog` 校验覆盖率、许可文本与图标，并已接入 CI/Release。
- IDE 运行配置 `Aluer - 桌面打包（Linux / Windows / macOS）` 调用 `scripts/package-desktop.sh`：自动切换到 `PlatformBuild` 打包，完成后切回原分支，并把安装包/便携包复制到仓库根 `dist/`。jpackage 不支持跨平台打包，需在对应系统运行对应配置；打包前请确保 `PlatformBuild` 已合并最新 `main`。

## 测试约定

- 修改代码前后运行相关模块测试；提交前运行 `./gradlew test`。
- 测试结果以实际输出为准，不在文档中固定测试总数。
- 桌面端纯函数测试位于 `desktop/src/test/`，不依赖图形环境；界面视觉效果需要启动应用检查，见 [桌面端](DESKTOP_CLIENT.md)。
- IDE 运行配置位于 `.idea/runConfigurations/`；需要新增或修改调试配置时同步更新本文件或开发指南中的说明。
