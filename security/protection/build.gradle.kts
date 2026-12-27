// security:protection：审计、备份、聊天安全、惩罚、VPN 检测、世界管理与服务器协议防护
//
// M1 阶段迁移存量 Java 代码并保持原包名；后续阶段按目标目录树重命名包并逐步 Kotlin 化。

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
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
    api(project(":core"))
    implementation("org.springframework:spring-context")
    implementation(libs.jakarta.annotation.api)
    implementation(libs.slf4j.api)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
