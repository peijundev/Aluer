// operations:console：运维控制台服务（Mirage Shield、Operations Center、SSH 网关、引擎握手）
// 与 AI 编排器（AluerSovereignEngine、AIAutonomousService，保持 com.aluer.ai 包名以打破循环依赖）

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
    api(project(":intelligence:ai"))
    api(project(":intelligence:kernel"))
    api(project(":intelligence:hooks"))
    api(project(":operations:monitor"))
    api(project(":security:defense"))
    api(project(":security:network"))
    api(project(":security:protection"))
    implementation("org.springframework:spring-context")
    implementation(libs.jsch)
    implementation(libs.slf4j.api)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
