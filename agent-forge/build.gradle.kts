// agent-forge：Forge 原生 Agent Mod（服务器侧，协议 v2，Minecraft 1.21.1）

plugins {
    id("net.minecraftforge.gradle") version "6.0.54"
}

// ForgeGradle 会自动注入 maven.minecraftforge.net 仓库；该站点在 GitHub Actions
// 等网络环境下经常超时或返回不完整元数据。依赖解析阶段改用镜像中的同一 Maven 仓库。
repositories.all {
    if (this is org.gradle.api.artifacts.repositories.MavenArtifactRepository &&
        url.host == "maven.minecraftforge.net"
    ) {
        setUrl("https://repo.spongepowered.org/repository/maven-public/")
    }
}

version = ""
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

minecraft {
    mappings("official", "1.21.1")
}

base {
    archivesName.set("aluer-serverutility-agent-forge-1.21.1")
}

dependencies {
    minecraft("net.minecraftforge:forge:1.21.1-52.1.22")
    implementation(project(":agent-common"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit.jupiter)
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
    manifest {
        attributes("MixinConfigs" to "aluer-agent.mixins.json")
    }
    archiveFileName.set("aluer-serverutility-agent-forge-1.21.1.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from({
        agentRuntimeBundle.files
            .filter { it.exists() }
            .filter { it.isDirectory || it.name.endsWith(".jar") }
            .filterNot { dep ->
                dep.name.startsWith("slf4j-api-") ||
                    dep.name.startsWith("forge-") ||
                    dep.name.startsWith("junit-")
            }
            .map { dep -> if (dep.isDirectory) dep else zipTree(dep) }
    })
    exclude(
        "META-INF/*.SF",
        "META-INF/*.DSA",
        "META-INF/*.RSA",
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "module-info.class",
    )
}

tasks.test {
    useJUnitPlatform()
}
