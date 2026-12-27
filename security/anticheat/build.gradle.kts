// security:anticheat：反作弊检测模块（战斗 / 移动 / 世界 / 玩家）与移植自 Grim 的数学工具
//
// M1 阶段迁移存量 Java 代码并保持原包名（含 ac.grim.grimac.utils.math 移植代码）。
// Lombok 仅被 Grim 数学库的少数类使用；PacketEvents API 仅编译期可见，运行时由服务端插件提供。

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
    implementation(libs.slf4j.api)

    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    compileOnly(libs.jetbrains.annotations)
    compileOnly(libs.packetevents.spigot)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
