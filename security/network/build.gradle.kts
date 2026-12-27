// security:network：网络边界防护、DDoS、协议安全、威胁情报与流量分析模块
//
// M1 阶段迁移存量 Java 代码并保持原包名；NetworkThreatFusionService 与 ProtocolAnalysisService
// 因与 defense 存在双向引用，按迁移方案归入 security:defense 但保留 com.aluer.network 包名。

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

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
