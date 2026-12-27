// env-manager：Environment Profile、.env 加载与注入、工作区与 Minecraft 服务器环境载入
//
// 纯 Kotlin 模块，不依赖 Spring；供 engine-server、agent-acp 与 desktop 客户端共享。
// Profile 的序列化模型定义在 :protocol 的 com.aluer.protocol.env 包中。

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    api(project(":protocol"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.snakeyaml)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
