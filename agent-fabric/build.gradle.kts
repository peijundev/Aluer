// agent-fabric：Fabric 原生 Agent Mod（服务器侧，协议 v2）
//
// 通过 Fabric Loom 针对 Minecraft 1.21.1 / Yarn mappings 编译并 remap 为生产 JAR；
// 运行时自包含 agent-common / protocol / Kotlin 运行时，并内嵌 Fabric API 供独立安装使用。

plugins {
    id("fabric-loom") version "1.10.5"
}

version = ""

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

base {
    archivesName.set("aluer-serverutility-agent-fabric-1.21.1")
}

val minecraftVersion = "1.21.1"

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    mappings("net.fabricmc:yarn:$minecraftVersion+build.3:v2")
    modImplementation("net.fabricmc:fabric-loader:0.16.10")
    modImplementation("net.fabricmc.fabric-api:fabric-api:0.116.0+1.21.1")
    include("net.fabricmc.fabric-api:fabric-api:0.116.0+1.21.1")

    implementation(project(":agent-common"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val agentRuntimeBundle by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = true
}

dependencies {
    agentRuntimeBundle(project(":agent-common"))
}

tasks.named<Jar>("jar") {
    dependsOn(":agent-common:jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from({
        agentRuntimeBundle.files
            .filter { it.exists() }
            .filter { it.isDirectory || it.name.endsWith(".jar") }
            .filterNot { dep ->
                dep.name.startsWith("slf4j-api-") ||
                    dep.name.startsWith("fabric-") ||
                    dep.name.startsWith("minecraft-") ||
                    dep.name.startsWith("junit-")
            }
            .map { dep -> if (dep.isDirectory) dep else zipTree(dep) }
    })
    exclude(
        "META-INF/*.SF",
        "META-INF/*.DSA",
        "META-INF/*.RSA",
        "META-INF/MANIFEST.MF",
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "module-info.class",
    )
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed", "passed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
