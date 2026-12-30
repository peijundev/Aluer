// agent-common：平台无关的 Agent 运行时（协议 v2 客户端/配置/命令校验/事件与告警公共规则）
//
// 被 Bukkit 插件与 Fabric/Forge/NeoForge Agent Mod 共同依赖；不依赖任何 Minecraft/Bukkit API，
// 目标字节码 Java 17，保持对 Minecraft 1.17+ 运行时与 Java 21/25 服务端的兼容。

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
    options.release.set(17)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":protocol"))
    implementation(libs.kotlinx.serialization.json)
    compileOnly(libs.slf4j.api)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.slf4j.api)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed", "passed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
