// Aluer ServerGuard 根构建脚本
//
// 版本统一在 gradle/libs.versions.toml 中维护，各子模块通过 version catalog 引用依赖与插件。
// Kotlin 插件在根项目以 apply false 声明，避免各子模块重复加载同一插件版本导致
// “Kotlin Gradle plugin was loaded multiple times in different subprojects” 构建失败。
// 目标：Kotlin + Java 混编，engine-server 产出 Spring Boot fat jar，agent-plugin 产出独立 Bukkit 插件 JAR，
// desktop 产出 Compose Multiplatform 桌面客户端。

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.spring.boot) apply false
}

allprojects {
    group = "com.aluer"
    version = "5.2.0"
}

// Web 控制台（web-console）构建辅助任务：方便 IDE 与命令行通过 Gradle 统一触发 npm 构建
tasks.register<Exec>("installWebConsole") {
    group = "build"
    description = "Install web console dependencies (npm ci)"
    workingDir = file("web-console")
    commandLine("npm", "ci")
}

tasks.register<Exec>("buildWebConsole") {
    group = "build"
    description = "Build Material 3 web console into engine-server static resources"
    workingDir = file("web-console")
    commandLine("npm", "run", "build")
}
