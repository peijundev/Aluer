// desktop：Compose Multiplatform Desktop GUI 库（Material 3 设计语言）
//
// 已合并入 Aluer 本体 JAR（aluer-serverutility.jar），由 desktop Profile 下的
// DesktopGuiLauncher 作为 Spring Bean 在同一 JVM 进程中与 Spring Boot/Spring Shell 一同启动。
// 本模块保留为 GUI 代码库与单元测试模块，并作为 engine-server 的运行时依赖；面向最终用户的
// 桌面原生包由 desktop-app 模块生成（JBR 运行时 + Compose nativeDistributions）。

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
