// agent-acp：ACP（Agent Client Protocol）客户端运行时
//
// 负责按 Environment Profile 启动本机 ACP Agent 子进程（claude-code-acp、codex-acp 或自定义适配器），
// 通过 JSON-RPC 2.0 完成 initialize / session/new / session/prompt / session/update /
// session/request_permission 与 fs / terminal 回调，并映射为引擎内部事件流。
// 纯 Kotlin 模块，不依赖 Spring。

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
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
