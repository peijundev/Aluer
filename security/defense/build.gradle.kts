// security:defense：主机与服务器防御模块（入侵检测、WAF、基线加固、取证、事件响应等）
//
// M1 阶段迁移存量 Java 代码并保持原包名；WafRequestFilter 因属于 Servlet 过滤层留待 engine-server 收口，
// NetworkThreatFusionService 与 ProtocolAnalysisService 从 network 迁入本模块以打破 defense/network 循环依赖。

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
    api(project(":security:network"))
    api(project(":security:protection"))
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
