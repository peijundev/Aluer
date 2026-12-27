// desktop：Compose Multiplatform Desktop 客户端（Material 3 设计语言）
//
// 支持两种运行形态：
// - 独立客户端：通过 HTTP/SSE/WS 连接任意 ServerGuard 引擎地址；
// - 本地内嵌模式（--embedded）：以子进程方式启动同仓库 serverguard.jar 后作为客户端连接。

import org.jetbrains.compose.desktop.application.dsl.TargetFormat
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

compose.desktop {
    application {
        mainClass = "com.aluer.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Msi, TargetFormat.Dmg)
            packageName = "Aluer-Desktop"
            packageVersion = "5.2.0"
            description = "Aluer ServerGuard Desktop Console"
            vendor = "Aluer"

            linux {
                packageName = "aluer-desktop"
            }
        }
    }
}
