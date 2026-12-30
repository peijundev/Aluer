// Aluer ServerUtility 根构建脚本
//
// 版本统一在 gradle/libs.versions.toml 中维护，各子模块通过 version catalog 引用依赖与插件。
// Kotlin 插件在根项目以 apply false 声明，避免各子模块重复加载同一插件版本导致
// “Kotlin Gradle plugin was loaded multiple times in different subprojects” 构建失败。
// 目标：Kotlin + Java 混编，主模块 :aluer（engine-server/）产出 Spring Boot fat jar，agent-plugin 产出独立 Bukkit 插件 JAR，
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


// 发布产物输出：一键构建主程序（内嵌 Bukkit/Fabric/Forge/NeoForge Agent 产物）并复制为唯一产物
// dist/aluer-serverutility.jar；程序启动/部署时会将内嵌 Agent 自动释放到 <AluerDir>/tools/。
// 使用 Copy 而非 Sync：dist/ 下可能存在运行期的 data/、server/ 等用户数据，发布任务不得清理。
tasks.register<Copy>("dist") {
    group = "distribution"
    description = "一键生成唯一发布产物 dist/aluer-serverutility.jar（自包含全部平台 Agent）"
    dependsOn(":aluer:bootJar")
    into(layout.projectDirectory.dir("dist"))
    from(project(":aluer").layout.buildDirectory.file("libs/aluer-serverutility.jar"))
    doLast {
        val dist = layout.projectDirectory.dir("dist").asFile
        // 清理旧版拆分的 Agent 目录与兼容副本，确保产物只有一个 aluer-serverutility.jar
        dist.resolve("agents").deleteRecursively()
        listOf("serverguard.jar", "serverguard-agent.jar").forEach { name ->
            dist.resolve(name).delete()
        }
        val mainJar = dist.resolve("aluer-serverutility.jar")
        check(mainJar.isFile && mainJar.length() > 0) { "主程序产物生成失败: ${mainJar.absolutePath}" }
    }
}
