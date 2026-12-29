// core：领域基础模块（模型、平台抽象、配置模型、RconClient、旧 Agent 消息定义）
//
// M1 阶段约定：存量 Java 文件保持原包名迁入本模块以保证零 import 改动；
// 本模块刻意不依赖 Spring，Spring 装配由 engine-server 的 CoreBeansConfig 负责。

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
    implementation(libs.gson)
    implementation(libs.slf4j.api)

    // Bukkit/Paper API 仅在平台检测/兼容类中编译期使用，运行时由 Minecraft 服务端提供
    compileOnly(libs.paper.api.legacy)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
