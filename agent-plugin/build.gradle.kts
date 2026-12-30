// agent-plugin：Bukkit/Paper 采集与执行 Agent（协议 v2），独立打包为 aluer-serverutility-agent-bukkit.jar
//
// 运行形态说明：
// - 本模块作为一个 Bukkit/Paper 插件 JAR 被 Minecraft 服务端直接加载，不是 Spring Boot 应用，
//   因此这里不引入任何 Spring 依赖；Agent 运行时所需的 Paper API、Gson、SLF4J 均由服务端提供。
// - protocol 模块提供协议 v2 的信封与强类型载荷定义，core 模块提供跨版本平台探测与
//   BukkitCompat 反射兼容层；两者都会被打进最终插件 JAR，保证插件可独立加载。
// - 最终 JAR 必须自包含 Kotlin 标准库与 kotlinx-serialization 运行时（Minecraft 服务端不会提供），
//   但必须排除 gson / slf4j-api（服务端已提供，重复打包会引发类加载冲突）以及 paper-api、测试依赖。

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    // agent 侧模块需兼容 Paper 1.17+ 的 Java 17 运行时
    options.release.set(17)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // 协议 v2 与平台兼容层以 api 暴露：它们既是编译依赖，也需要被打入最终插件 JAR
    api(project(":protocol"))
    api(project(":agent-common"))
    api(project(":core"))

    // protocol 内部以 implementation 引入 kotlinx-serialization-json，但其公开 API（JsonObject 等）
    // 直接出现在签名中，因此本模块编译期与运行期都需要显式引入
    implementation(libs.kotlinx.serialization.json)

    // 以下依赖由 Minecraft 服务端运行时提供，仅编译期需要
    compileOnly(libs.paper.api.legacy)
    compileOnly(libs.jetbrains.annotations)
    compileOnly(libs.slf4j.api)

    // 单元测试：JUnit 5 + Kotlin 测试代码；测试运行期需要 JUnit Platform Launcher
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

/**
 * 需要打入插件 JAR 的运行时依赖集合。
 *
 * runtimeClasspath 中会同时出现：
 * - 本模块的运行时依赖（Kotlin stdlib、kotlinx-serialization、protocol/core 的项目 JAR）
 * - core 传递进来的 gson 与 slf4j-api（服务端已提供，必须排除，避免插件类加载器遮蔽服务端实现）
 * 因此这里按文件名做精确过滤，只保留自包含运行时所需的库。
 */
val bundleRuntimeClasspath = configurations.runtimeClasspath

tasks.jar {
    archiveFileName.set("aluer-serverutility-agent-bukkit.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    manifest {
        attributes(
            "Implementation-Title" to "Aluer ServerUtility Agent",
            "Implementation-Version" to project.version
        )
    }

    // 解包运行时依赖快照，将 Kotlin/序列化运行时与 protocol/core 类合并进同一插件 JAR
    dependsOn(bundleRuntimeClasspath)

    from({
        bundleRuntimeClasspath.get()
            .filter { it.exists() }
            .filter { it.isDirectory || (it.isFile && it.name.endsWith(".jar")) }
            .filterNot { dep ->
                // 服务端已提供的依赖不打入插件 JAR，避免类加载冲突
                val name = dep.name
                name.startsWith("gson-") ||
                    name.startsWith("slf4j-api-") ||
                    name.startsWith("paper-api-") ||
                    name.startsWith("junit-")
            }
            .map { dep -> if (dep.isDirectory) dep else zipTree(dep) }
    })

    // 去除签名与许可证文件，避免 fat JAR 携带无效签名导致服务端校验失败
    exclude(
        "META-INF/*.SF",
        "META-INF/*.DSA",
        "META-INF/*.RSA",
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "module-info.class"
    )
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed", "passed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
