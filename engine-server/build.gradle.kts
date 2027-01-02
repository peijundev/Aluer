// :aluer（源码目录 engine-server）：Spring Boot 引擎主模块
//
// M0 阶段说明：
// - 暂时直接把仓库根目录既有 src/main/java、src/main/resources、src/test/java 作为源目录，
//   在不改动业务代码的前提下验证 Gradle 构建与 456 项存量测试的等价性；
// - 后续迁移阶段会把源码按目标目录树迁入 core / security / intelligence / operations / engine-server 等模块。
// - 同时启用 Kotlin JVM 插件，后续新代码可直接放在本模块 src/main/kotlin，并与存量 Java 混编。

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.spring.boot)
    kotlin("plugin.lombok")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(platform(libs.spring.boot.dependencies))
    testImplementation(platform(libs.spring.boot.dependencies))

    implementation(project(":core"))
    implementation(project(":protocol"))
    implementation(project(":agent-acp"))
    implementation(project(":env-manager"))
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation(project(":security:anticheat"))
    implementation(project(":security:network"))
    implementation(project(":security:defense"))
    implementation(project(":security:protection"))
    implementation(project(":intelligence:ai"))
    implementation(project(":intelligence:ml"))
    implementation(project(":intelligence:kernel"))
    implementation(project(":intelligence:hooks"))
    implementation(project(":operations:monitor"))
    implementation(project(":operations:notify"))
    implementation(project(":operations:console"))
    implementation(project(":operations:cli"))
    implementation(project(":operations:deploy"))
    implementation(project(":operations:selfhost"))
    implementation(project(":operations:bedrock:common"))
    implementation(project(":operations:bedrock:bds"))
    implementation(project(":operations:bedrock:levilamina"))
    implementation(project(":operations:bedrock:endstone"))
    implementation(project(":operations:bedrock:nukkit"))
    implementation(project(":operations:bedrock:pocketmine"))
    implementation(project(":operations:bedrock:endlink"))
    // 合并 GUI（Compose Desktop）与 CLI/引擎为单一 Aluer 本体 JAR
    implementation(project(":desktop"))

    // Kotlin 运行时与协程/序列化（后续新代码使用）
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    // 与既有 pom.xml 对齐的后端依赖
    implementation(libs.spring.boot.starter)
    implementation(libs.spring.boot.starter.web)
    implementation(libs.spring.boot.starter.websocket)
    implementation(libs.spring.boot.starter.mail)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.shell.starter)
    implementation(libs.snakeyaml)
    implementation(libs.javax.mail)
    implementation(libs.commons.math3)
    implementation(libs.gson)
    implementation(libs.jsch)
    implementation(libs.spring.boot.configuration.processor)

    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)

    // Paper/Bukkit 插件模式相关 API：运行时由服务端提供（与 pom.xml 的 provided 保持一致）
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)
    compileOnly(libs.jetbrains.annotations)

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(kotlin("test"))
}

springBoot {
    mainClass.set("com.aluer.ServerGuardApplication")
}

// Compose Multiplatform 1.13 同时引入 org.jetbrains.compose.runtime 的兼容空壳 JAR 与
// androidx.compose.runtime 的实际实现 JAR（同名文件 runtime-desktop / runtime-saveable-desktop）；
// 合并进单一 fat jar 时排除空壳，保留包含真实类的 androidx 实现，避免 bootJar 重名冲突或选到空 JAR。
configurations.configureEach {
    exclude(group = "org.jetbrains.compose.runtime", module = "runtime-desktop")
    exclude(group = "org.jetbrains.compose.runtime", module = "runtime-saveable-desktop")
}

// 将 Bukkit/Fabric/Forge/NeoForge Agent 产物内嵌进主程序 JAR，发布时只需一个 aluer-serverutility.jar；
// 程序启动/部署时由 EmbeddedAgentExtractor 自动释放到 <AluerDir>/tools/。
val embeddedAgentToolsDir = layout.buildDirectory.dir("generated/embedded-agents/aluer/tools")
val embeddedAgentSpecs = listOf(
    Triple("bukkit", "1.21.1", "agent-plugin/build/libs/aluer-serverutility-agent-bukkit.jar"),
    Triple("fabric", "1.21.1", "agent-fabric/build/libs/aluer-serverutility-agent-fabric-1.21.1.jar"),
    Triple("forge", "1.21.1", "agent-forge/build/libs/aluer-serverutility-agent-forge-1.21.1.jar"),
    Triple("neoforge", "1.21.1", "agent-neoforge/build/libs/aluer-serverutility-agent-neoforge-1.21.1.jar"),
)
// 桌面安装包在 macOS 上不需要（也不应）配置 ForgeGradle；CI 可传入预构建 Agent 目录，
// 直接使用 Linux 构建任务产出的 Agent JAR，并配合 --configure-on-demand 避开平台工具链配置。
val prebuiltAgentsDir: File? = providers.gradleProperty("aluer.prebuiltAgentsDir").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.let { rootProject.file(it) }
val prebuiltAgentFiles = prebuiltAgentsDir
    ?.let { dir -> embeddedAgentSpecs.map { (_, _, path) -> File(dir, File(path).name) } }
    .orEmpty()

val prepareEmbeddedAgents = tasks.register("prepareEmbeddedAgents") {
    group = "build"
    description = "收集 Bukkit/Fabric/Forge/NeoForge Agent 产物并生成内嵌清单"
    if (prebuiltAgentsDir == null) {
        dependsOn(":agent-plugin:jar", ":agent-fabric:remapJar", ":agent-forge:jar", ":agent-neoforge:jar")
        inputs.files(embeddedAgentSpecs.map { (_, _, path) -> rootProject.layout.projectDirectory.file(path) })
    } else {
        inputs.files(prebuiltAgentFiles)
    }
    outputs.dir(embeddedAgentToolsDir)
    doLast {
        val outDir = embeddedAgentToolsDir.get().asFile
        outDir.deleteRecursively()
        outDir.mkdirs()
        val lines = ArrayList<String>()
        lines.add("agents.count=${embeddedAgentSpecs.size}")
        embeddedAgentSpecs.forEachIndexed { index, (platform, gameVersion, relativePath) ->
            val source = if (prebuiltAgentsDir != null) {
                File(prebuiltAgentsDir, File(relativePath).name)
            } else {
                rootProject.layout.projectDirectory.file(relativePath).asFile
            }
            check(source.isFile) { "缺少 Agent 产物: ${source.absolutePath}（请先构建对应 Agent 模块或检查 -Paluer.prebuiltAgentsDir）" }
            val fileName = source.name
            source.copyTo(outDir.resolve(fileName), overwrite = true)
            val digest = MessageDigest.getInstance("SHA-256")
            source.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            lines.add("agent.$index.platform=$platform")
            lines.add("agent.$index.gameVersion=$gameVersion")
            lines.add("agent.$index.fileName=$fileName")
            lines.add("agent.$index.sha256=$sha256")
            lines.add("agent.$index.size=${source.length()}")
        }
        outDir.resolve("agents.properties").writeText(lines.joinToString("\n") + "\n")
    }
}

// 内嵌 Agent 作为普通类路径资源进入 :aluer 的 JAR，bootJar 与桌面分发的平铺类路径
// 都能通过同一个 `aluer/tools/agents.properties` 找到它们，避免只在 bootJar 里注入一次。
sourceSets.main {
    resources.srcDir(layout.buildDirectory.dir("generated/embedded-agents"))
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(prepareEmbeddedAgents)
}

tasks.bootJar {
    archiveFileName.set("aluer-serverutility.jar")
}

// IDE / 本地 bootRun：保证 Spring Shell 可从 Gradle 运行控制台读取交互输入
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    standardInput = System.`in`
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
    // 测试为纯单元测试，无需 Spring 上下文；保持与 Maven Surefire 相同的行为
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
