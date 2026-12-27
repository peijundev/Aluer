// intelligence:kernel：Aluer Kernel 信号融合引擎、内核任务总线与自愈编排模块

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
    api(project(":security:defense"))
    api(project(":security:protection"))
    api(project(":operations:monitor"))
    implementation("org.springframework:spring-context")
    implementation(libs.slf4j.api)

    testImplementation(project(":security:network"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
