// Aluer ServerUtility Gradle 多模块根设置
//
// 项目名 Aluer；主模块 Gradle 名为 :aluer，源目录沿用 engine-server/（避免与根目录启动脚本 aluer 冲突）。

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
    plugins {
        kotlin("plugin.lombok") version "2.5.0"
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

rootProject.name = "Aluer"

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
    ":operations:bedrock:common",
    ":operations:bedrock:bds",
    ":operations:bedrock:levilamina",
    ":operations:bedrock:endstone",
    ":operations:bedrock:nukkit",
    ":operations:bedrock:pocketmine",
    ":operations:bedrock:endlink",
    ":aluer",
    ":agent-common",
    ":agent-plugin",
    ":agent-fabric",
    ":agent-neoforge",
    ":agent-forge",
    ":desktop",
    ":desktop-app"
)

// 主模块 :aluer 的源码目录保持为 engine-server/（根目录 aluer 为启动脚本）
project(":aluer").projectDir = file("engine-server")
