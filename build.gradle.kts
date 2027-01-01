// Aluer ServerUtility 根构建脚本
//
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.util.zip.ZipFile
//
// 版本统一在 gradle/libs.versions.toml 中维护，各子模块通过 version catalog 引用依赖与插件。
// Kotlin 插件在根项目以 apply false 声明，避免各子模块重复加载同一插件版本导致
// “Kotlin Gradle plugin was loaded multiple times in different subprojects” 构建失败。
// 目标：Kotlin + Java 混编，主模块 :aluer（engine-server/）产出 Spring Boot fat jar，agent-plugin 产出独立 Bukkit 插件 JAR，
// desktop 产出 Compose Multiplatform 桌面客户端。

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.spring.boot) apply false
}

allprojects {
    group = "com.aluer"
    version = "6.0.0"
}

// 发布产物输出：一键构建主程序（内嵌 Bukkit/Fabric/Forge/NeoForge Agent 产物）并复制为唯一产物
// dist/aluer-serverutility.jar；程序启动/部署时会将内嵌 Agent 自动释放到 <AluerDir>/tools/。
// 使用 Copy 而非 Sync：dist/ 下可能存在运行期的 data/、server/ 等用户数据，发布任务不得清理。
tasks.register<Copy>("dist") {
    group = "distribution"
    description = "一键生成唯一发布产物 dist/aluer-serverutility.jar（自包含全部平台 Agent）"
    dependsOn(":aluer:bootJar")
    into(layout.projectDirectory.dir("dist"))
    from(project(":aluer").layout.buildDirectory.file("libs/aluer-serverutility.jar"))
    doLast {
        val dist = layout.projectDirectory.dir("dist").asFile
        // 清理旧版拆分的 Agent 目录与兼容副本，确保产物只有一个 aluer-serverutility.jar
        dist.resolve("agents").deleteRecursively()
        listOf("serverguard.jar", "serverguard-agent.jar").forEach { name ->
            dist.resolve(name).delete()
        }
        val mainJar = dist.resolve("aluer-serverutility.jar")
        check(mainJar.isFile && mainJar.length() > 0) { "主程序产物生成失败: ${mainJar.absolutePath}" }
    }
}

// ─── 关于页组件目录 ────────────────────────────────────────────────────────
// desktop/about/manifest.json 是组件与许可证映射的唯一事实源；以下任务从 dist JAR 读取实际
// 第三方运行时 artifact，补齐版本并校验覆盖率，避免新依赖漏进「关于」页或许可证过期。

@Suppress("UNCHECKED_CAST")
private fun readAboutJson(file: File): Map<String, Any?> =
    JsonSlurper().parse(file) as Map<String, Any?>

private fun aboutBuildInfo(): Map<String, Any?> = linkedMapOf(
    "appVersion" to version.toString(),
    "gradleVersion" to gradle.gradleVersion,
    "springBootVersion" to libs.versions.springBoot.get(),
    "kotlinVersion" to libs.versions.kotlin.get(),
    "composeVersion" to libs.versions.compose.get(),
)

@Suppress("UNCHECKED_CAST")
private fun buildAboutCatalog(
    manifestFile: File,
    distJar: File,
    resourcesRoot: File,
    projectVersion: String,
    projectArtifactNames: Set<String>,
    buildInfo: Map<String, Any?>,
): Pair<Map<String, Any?>, Map<String, Any?>> {
    check(manifestFile.isFile) { "缺少组件清单: ${manifestFile.absolutePath}" }
    check(distJar.isFile) { "缺少发布产物: ${distJar.absolutePath}（先运行 ./gradlew dist）" }

    val manifest = readAboutJson(manifestFile)
    val categories = (manifest["categories"] as? List<Map<String, Any?>>)
        ?: error("manifest.categories 格式错误")
    val components = (manifest["components"] as? List<Map<String, Any?>>)
        ?: error("manifest.components 格式错误")
    val categoryIds = categories.map { it["id"] as? String ?: error("类别缺少 id") }
    check(categoryIds.distinct().size == categoryIds.size) { "manifest 中存在重复类别 id" }

    val artifactVersions = sortedMapOf<String, MutableSet<String>>()
    ZipFile(distJar).use { zip ->
        val entries = zip.entries().asSequence()
            .filter { it.name.startsWith("BOOT-INF/lib/") && it.name.endsWith(".jar") }
        for (entry in entries) {
            val fileName = entry.name.substringAfterLast('/')
            val match = Regex("^(.*)-(\\d[^-]*(?:[.-][^-]*)*)\\.jar$").matchEntire(fileName)
                ?: error("无法解析运行时 JAR 文件名: $fileName")
            val artifact = match.groupValues[1]
            val artifactVersion = match.groupValues[2]
            if (artifact in projectArtifactNames && artifactVersion == projectVersion) continue
            artifactVersions.getOrPut(artifact) { linkedSetOf() }.add(artifactVersion)
        }
    }

    val owners = mutableMapOf<String, String>()
    for (component in components) {
        val componentId = component["id"] as? String ?: error("组件缺少 id")
        check(componentId.isNotBlank()) { "组件 id 不能为空" }
        check(componentId !in owners) { "组件 id 重复: $componentId" }
        check(component["category"] in categoryIds) { "组件 $componentId 的类别不存在: ${component["category"]}" }
        val artifacts = (component["artifacts"] as? List<String>).orEmpty()
        for (artifact in artifacts) {
            val previous = owners.put(artifact, componentId)
            check(previous == null || previous == componentId) {
                "运行时 artifact $artifact 被多个组件声明: $previous / $componentId"
            }
        }
    }

    val declaredArtifacts = owners.keys
    val missingInManifest = artifactVersions.keys - declaredArtifacts
    check(missingInManifest.isEmpty()) {
        "以下运行时依赖未在 desktop/about/manifest.json 中登记: ${missingInManifest.sorted().joinToString(", ")}"
    }
    val missingInDist = declaredArtifacts - artifactVersions.keys
    check(missingInDist.isEmpty()) {
        "manifest 中登记的运行时 artifact 不在当前 dist 中: ${missingInDist.sorted().joinToString(", ")}"
    }

    val resolvedComponents = components.map { component ->
        val artifacts = (component["artifacts"] as? List<String>).orEmpty()
        val resolvedVersion = if (artifacts.isNotEmpty()) {
            artifacts.flatMap { artifactVersions[it].orEmpty() }.distinct().sorted().joinToString(" / ")
                .ifEmpty { error("组件 ${component["id"]} 未匹配到任何运行时 artifact") }
        } else {
            (component["version"] as? String)?.takeIf { it.isNotBlank() }
                ?: error("非运行时组件 ${component["id"]} 缺少 version")
        }
        val licenseIds = (component["licenseIds"] as? List<String>).orEmpty()
        check(licenseIds.isNotEmpty()) { "组件 ${component["id"]} 缺少 licenseIds" }
        for (licenseId in licenseIds) {
            val licenseFile = File(resourcesRoot, "about/licenses/${licenseId.lowercase()}.txt")
            check(licenseFile.isFile && licenseFile.length() > 0) {
                "缺少许可证文本: ${licenseFile.relativeTo(resourcesRoot)}（组件 ${component["id"]}）"
            }
        }
        val icon = component["icon"] as? String
        if (!icon.isNullOrBlank()) {
            check(File(resourcesRoot, icon).isFile) { "缺少组件图标: $icon（组件 ${component["id"]}）" }
        }
        linkedMapOf<String, Any?>(
            "id" to component["id"],
            "name" to component["name"],
            "category" to component["category"],
            "summary" to component["summary"],
            "homepage" to component["homepage"],
            "version" to resolvedVersion,
            "licenseIds" to licenseIds,
            "icon" to icon,
            "notice" to component["notice"],
            "artifacts" to artifacts,
        )
    }

    val catalog = linkedMapOf<String, Any?>(
        "categories" to categories,
        "components" to resolvedComponents,
    )
    return catalog to buildInfo
}

val aboutManifestFile = layout.projectDirectory.file("desktop/about/manifest.json")
val aboutResourcesRoot = layout.projectDirectory.dir("desktop/src/main/resources")
val aboutCatalogFile = aboutResourcesRoot.file("about/catalog.json")
val aboutBuildInfoFile = aboutResourcesRoot.file("about/build-info.json")

tasks.register("generateAboutCatalog") {
    group = "distribution"
    description = "根据 desktop/about/manifest.json 与 dist 产物生成关于页组件目录和构建信息"
    dependsOn("dist")
    inputs.file(aboutManifestFile)
    inputs.file(layout.projectDirectory.file("dist/aluer-serverutility.jar"))
    outputs.file(aboutCatalogFile)
    outputs.file(aboutBuildInfoFile)
    doLast {
        val (catalog, buildInfo) = buildAboutCatalog(
            manifestFile = aboutManifestFile.asFile,
            distJar = layout.projectDirectory.file("dist/aluer-serverutility.jar").asFile,
            resourcesRoot = aboutResourcesRoot.asFile,
            projectVersion = version.toString(),
            projectArtifactNames = rootProject.subprojects.map { it.name }.toSet() + "aluer",
            buildInfo = aboutBuildInfo(),
        )
        aboutCatalogFile.asFile.apply {
            parentFile.mkdirs()
            writeText(JsonOutput.prettyPrint(JsonOutput.toJson(catalog)) + "\n")
        }
        aboutBuildInfoFile.asFile.apply {
            parentFile.mkdirs()
            writeText(JsonOutput.prettyPrint(JsonOutput.toJson(buildInfo)) + "\n")
        }
        logger.lifecycle("About catalog generated: ${aboutCatalogFile.asFile}")
    }
}

tasks.register("validateAboutCatalog") {
    group = "verification"
    description = "校验关于页组件目录与 dist 产物、许可文本、图标一致"
    dependsOn("dist")
    inputs.file(aboutManifestFile)
    inputs.file(layout.projectDirectory.file("dist/aluer-serverutility.jar"))
    doLast {
        val (expectedCatalog, expectedBuildInfo) = buildAboutCatalog(
            manifestFile = aboutManifestFile.asFile,
            distJar = layout.projectDirectory.file("dist/aluer-serverutility.jar").asFile,
            resourcesRoot = aboutResourcesRoot.asFile,
            projectVersion = version.toString(),
            projectArtifactNames = rootProject.subprojects.map { it.name }.toSet() + "aluer",
            buildInfo = aboutBuildInfo(),
        )
        check(aboutCatalogFile.asFile.isFile && aboutBuildInfoFile.asFile.isFile) {
            "缺少关于页生成资源，请运行 ./gradlew generateAboutCatalog"
        }
        val actualCatalog = readAboutJson(aboutCatalogFile.asFile)
        val actualBuildInfo = readAboutJson(aboutBuildInfoFile.asFile)
        check(actualCatalog == expectedCatalog) {
            "about/catalog.json 已过期，请运行 ./gradlew generateAboutCatalog"
        }
        check(actualBuildInfo == expectedBuildInfo) {
            "about/build-info.json 已过期，请运行 ./gradlew generateAboutCatalog"
        }
        logger.lifecycle("About catalog validation passed.")
    }
}
