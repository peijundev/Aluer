// desktop：Compose Multiplatform Desktop GUI 库（Material 3 设计语言）
//
// 已合并入 Aluer 本体 JAR（engine-server / serverguard.jar），由 AluerLauncher 在同一 JVM，
// 进程中与 Spring Boot CLI 一同启动；不再产出独立的桌面安装包或可执行发行版。
// 本模块保留为 GUI 代码库与单元测试模块，并作为 engine-server 的运行时依赖。
// 仍支持通过 HTTP/SSE 连接远程引擎（独立模式由 AluerLauncher 传参控制）。

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":protocol"))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
