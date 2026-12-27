// operations:cli：Spring Shell 命令行（管理命令、测试命令、AI 终端）与 TestService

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
    api(project(":operations:console"))
    api(project(":operations:monitor"))
    api(project(":operations:notify"))
    api(project(":security:anticheat"))
    api(project(":security:defense"))
    api(project(":security:network"))
    api(project(":security:protection"))
    implementation(libs.spring.shell.starter)
    implementation("org.springframework:spring-context")
    implementation(libs.slf4j.api)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
