// operations:deploy：第三方插件系统（PluginManager、PluginClassLoader 等）与 Agent 自动注入服务
//
// M1 阶段迁移存量 Java 代码并保持原包名；PluginSystemService 作为 Spring 装配层留在 engine-server。
// 测试类路径需包含 agent-plugin 模块，以便 AgentDeployServiceTest 扫描插件类与资源。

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
    implementation(project(":protocol"))
    api(project(":operations:monitor"))
    implementation("org.springframework:spring-context")
    implementation(libs.jakarta.annotation.api)
    implementation(libs.slf4j.api)
    implementation(libs.snakeyaml)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
