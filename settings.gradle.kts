// Aluer ServerUtility Gradle 多模块根设置
//
// 项目名 Aluer；主模块 Gradle 名为 :aluer，源目录沿用 engine-server/（避免与根目录启动脚本 aluer 冲突）。

pluginManagement {
    repositories {
        // 本地优先使用阿里云镜像加速；CI 直接使用官方仓库，避免镜像 502 导致发布中断
        if (System.getenv("CI") != "true") {
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/public")
            maven("https://maven.aliyun.com/repository/google")
        }
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases")
        // ForgeGradle 及其工具链改从稳定镜像获取，避开 maven.minecraftforge.net 在 CI 上的超时
        maven("https://repo.spongepowered.org/repository/maven-public/")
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
        // 本地优先阿里云镜像；CI 直连官方仓库，避免镜像不稳定影响发布
        if (System.getenv("CI") != "true") {
            maven("https://maven.aliyun.com/repository/public")
            maven("https://maven.aliyun.com/repository/google")
        }
        mavenCentral()
        google()
        // PaperMC API 与 PacketEvents 依赖仓库（与既有 Maven 配置一致）
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://repo.codemc.io/repository/maven-releases/")
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases")
        // ForgeGradle 及其工具链改从稳定镜像获取，避开 maven.minecraftforge.net 在 CI 上的超时
        maven("https://repo.spongepowered.org/repository/maven-public/")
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
