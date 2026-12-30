// Aluer ServerUtility Gradle 多模块根设置
//
// M0 阶段：建立多模块骨架与依赖仓库；存量 Java 代码暂时由 :engine-server 以根 src/ 作为源目录编译，
// 以便在不改动业务代码的前提下验证 Gradle 与既有 456 项测试的等价性。后续阶段再按目标目录树拆分模块。

pluginManagement {
    repositories {
        // 优先使用阿里云镜像加速插件与依赖解析，官方仓库作为兜底
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases")
        maven("https://maven.minecraftforge.net/")
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        // 阿里云镜像优先，减轻海外仓库下载超时问题
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/google")
        mavenCentral()
        google()
        // PaperMC API 与 PacketEvents 依赖仓库（与既有 Maven 配置一致）
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://repo.codemc.io/repository/maven-releases/")
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases")
        maven("https://maven.minecraftforge.net/")
    }
}

rootProject.name = "aluer-serverguard"

include(
    ":protocol",
    ":env-manager",
    ":agent-acp",
    ":core",
    ":security:anticheat",
    ":security:network",
    ":security:defense",
    ":security:protection",
    ":intelligence:ai",
    ":intelligence:ml",
    ":intelligence:kernel",
    ":intelligence:hooks",
    ":operations:monitor",
    ":operations:notify",
    ":operations:console",
    ":operations:cli",
    ":operations:deploy",
    ":operations:selfhost",
    ":engine-server",
    ":agent-common",
    ":agent-plugin",
    ":agent-fabric",
    ":agent-neoforge",
    ":agent-forge",
    ":desktop"
)
