// intelligence:ml：机器学习与行为分析模块（玩家画像、战斗模式识别、移动分析、威胁评分）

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
    api(project(":security:anticheat"))
    implementation("org.springframework:spring-context")
    implementation(libs.slf4j.api)
    implementation(libs.commons.math3)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
