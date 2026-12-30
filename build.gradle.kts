// Aluer ServerUtility 根构建脚本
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


// 发布产物输出：构建引擎可执行 JAR 与独立 Agent 插件 JAR 并统一复制到根目录 dist/
// 使用 Copy 而非 Sync：Aluer 的 `data/`、`server/` 等运行期数据默认位于 JAR 所在目录（通常是 dist/），
// 发布任务不能清理这些用户数据或托管 Java 目录中的符号链接。
tasks.register<Copy>("dist") {
    group = "distribution"
    description = "生成发布产物到 dist/：Aluer 本体、Bukkit Agent 与 Fabric/Forge/NeoForge 原生 Agent Mod，并保留旧名兼容副本"
    dependsOn(
        ":engine-server:bootJar",
        ":agent-plugin:jar",
        ":agent-fabric:remapJar",
        ":agent-neoforge:jar",
        ":agent-forge:jar",
    )
    into(layout.projectDirectory.dir("dist"))
    from(layout.projectDirectory.file("engine-server/build/libs/aluer-serverutility.jar"))
    into("agents/bukkit") {
        from(layout.projectDirectory.file("agent-plugin/build/libs/aluer-serverutility-agent-bukkit.jar"))
    }
    into("agents/fabric/1.21.1") {
        from(layout.projectDirectory.file("agent-fabric/build/libs/aluer-serverutility-agent-fabric-1.21.1.jar"))
    }
    into("agents/neoforge/1.21.1") {
        from(layout.projectDirectory.file("agent-neoforge/build/libs/aluer-serverutility-agent-neoforge-1.21.1.jar"))
    }
    into("agents/forge/1.21.1") {
        from(layout.projectDirectory.file("agent-forge/build/libs/aluer-serverutility-agent-forge-1.21.1.jar"))
    }
    doLast {
        // 旧名兼容副本（deprecated）：保留一段时间避免破坏既有部署脚本
        val dist = layout.projectDirectory.dir("dist").asFile
        val mainJar = dist.resolve("aluer-serverutility.jar")
        val agentJar = dist.resolve("agents/bukkit/aluer-serverutility-agent-bukkit.jar")
        if (mainJar.isFile) mainJar.copyTo(dist.resolve("serverguard.jar"), overwrite = true)
        if (agentJar.isFile) agentJar.copyTo(dist.resolve("serverguard-agent.jar"), overwrite = true)
    }
}
