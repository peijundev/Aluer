// intelligence:ai：AI/预测/阈值与检测器模块
//
// M1 阶段迁移存量 Java 代码（AluerSovereignEngine 与 AIAutonomousService 在 operations:console 中，
// 以打破 ai 与 kernel/defense 的循环依赖）；原内置模型客户端已在 M3 阶段移除，相关能力迁移到 ACP Hooks。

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
    implementation(libs.gson)
    implementation(libs.slf4j.api)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
