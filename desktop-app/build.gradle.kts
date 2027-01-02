// desktop-app：桌面原生分发包（JBR 运行时 + Compose/packaging）。
//
// 与 :aluer 的单一 JAR 不同，这里使用普通类路径启动 ServerGuardApplication，由 Compose
// nativeDistributions（jpackage + jlink）生成 app-image 与平台安装包；dist/aluer-serverutility.jar
// 的构建与校验保持不变。

import org.gradle.api.tasks.Sync
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(project(":aluer"))
    implementation(project(":desktop"))
    implementation(project(":protocol"))
    implementation(compose.desktop.currentOs)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// ---------------------------------------------------------------------------
// JBR SDK 解析：优先显式 -PjbrHome / JBR_HOME；否则下载官方 JBRSDK 并校验 SHA-512。
// 运行时只做构建期下载，应用启动时不会联网拉取运行时。
// ---------------------------------------------------------------------------

val jbrVersion = libs.versions.jbr.get()
val jbrBuild = libs.versions.jbrBuild.get()

val jbrPlatform: String = run {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val arch = System.getProperty("os.arch").orEmpty().lowercase()
    val normalizedArch = when (arch) {
        "amd64", "x86_64" -> "x64"
        "aarch64", "arm64" -> "aarch64"
        else -> error("不支持的 JBR 架构: $arch（支持 x64/aarch64）")
    }
    when {
        os.contains("win") -> "windows-$normalizedArch"
        os.contains("mac") || os.contains("darwin") -> "osx-$normalizedArch"
        os.contains("linux") -> "linux-$normalizedArch"
        else -> error("不支持的 JBR 平台: $os/$arch")
    }
}

// 来自官方发布页的 .checksum 文件（jbrsdk-21.0.13.1-<platform>-b1163.136.tar.gz）。
val jbrChecksums = mapOf(
    "linux-x64" to "ea1ea2d7b94f9e598e2867f362a9a33136a272a2f14c153d138085f42f2f8b3e4ef707eb0db69cba98c2b6ff2c605b3e2aea938173a502d854c6f5a50650ece4",
    "linux-aarch64" to "1d642ddd5325d6d92b02e5c5d07b39a2b351087b2930de581f6be274b8aa428b0082e3a99f4a986f54f5d0725a457c487cc24c360ce691c6437bc9809672757d",
    "osx-x64" to "56e8f8ad9118fc493aeec48fe36d6991e8e2c28dc5693d82160038382a9fe4f22acda68fdb13f3525556f225d8cb543745cf19dda4e7bfae8fa5fde6b6ab3a3e",
    "osx-aarch64" to "5626e2d7563195bcb21559b8cddc97498827a258af19439abb3555d038cafed6969b721fde019f66445c5685d107c60faf5808750e31f0168132e43cf069bde1",
    "windows-x64" to "e874c5f8124c690cf944a87c2a08e13d1632e298f223da4574fcfec6af1e8df949551ff00e18dad2fc14967066068f0c4b15bf82159155ff9c2bb0dde8299642",
    "windows-aarch64" to "63418d399c698266f19c336591f6314456b09098c83ab6ef19b499e50eac77d7c497017cd5b7c67768c78bd6246bfed4a68d8fbb89dc21d6c9ca17852a4095b0",
)

val jbrArchiveName = "jbrsdk-$jbrVersion-$jbrPlatform-$jbrBuild.tar.gz"
val jbrDownloadUrl = "https://cache-redirector.jetbrains.com/intellij-jbr/$jbrArchiveName"
val jbrChecksum = jbrChecksums[jbrPlatform]
    ?: error("缺少 JBR $jbrVersion 在 $jbrPlatform 上的 SHA-512 校验值，请先补充到 desktop-app/build.gradle.kts")

val explicitJbrHome: String? = providers.gradleProperty("jbrHome").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: System.getenv("JBR_HOME")?.trim()?.takeIf { it.isNotEmpty() }

val jbrSdkDir: File = if (explicitJbrHome != null) {
    val home = File(explicitJbrHome).absoluteFile
    val javaBinary = if (jbrPlatform.startsWith("windows")) "java.exe" else "java"
    check(File(home, "bin/$javaBinary").isFile) {
        "JBR_HOME 无效，未找到 ${File(home, "bin/$javaBinary")}"
    }
    home
} else {
    layout.buildDirectory.dir("jbr/jbrsdk-$jbrVersion-$jbrPlatform-$jbrBuild").get().asFile
}

if (explicitJbrHome == null) {
    tasks.register("prepareJbrSdk") {
        group = "compose desktop"
        description = "下载并校验 JBR $jbrVersion ($jbrPlatform)，供 jlink/jpackage 生成桌面运行时"
        inputs.property("url", jbrDownloadUrl)
        inputs.property("sha512", jbrChecksum)
        outputs.dir(jbrSdkDir)
        doLast {
            val javaBinary = if (jbrPlatform.startsWith("windows")) "java.exe" else "java"
            if (File(jbrSdkDir, "bin/$javaBinary").isFile) return@doLast

            val workDir = layout.buildDirectory.dir("jbr/.work-$jbrPlatform").get().asFile
            workDir.mkdirs()
            val archive = File(workDir, jbrArchiveName)
            val temp = File(workDir, "$jbrArchiveName.part")

            val client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build()
            val request = HttpRequest.newBuilder(URI(jbrDownloadUrl))
                .timeout(Duration.ofMinutes(15))
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            check(response.statusCode() == 200) {
                "下载 JBR 失败: HTTP ${response.statusCode()} ($jbrDownloadUrl)"
            }
            val digest = MessageDigest.getInstance("SHA-512")
            response.body().use { input ->
                Files.newOutputStream(temp.toPath()).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(jbrChecksum, ignoreCase = true)) {
                temp.delete()
                "JBR 校验失败: 期望 $jbrChecksum，实际 $actual"
            }
            Files.move(temp.toPath(), archive.toPath(), StandardCopyOption.REPLACE_EXISTING)

            val extractDir = File(workDir, "extract").apply { deleteRecursively(); mkdirs() }
            project.copy {
                from(project.tarTree(project.resources.gzip(archive)))
                into(extractDir)
            }
            // macOS JBRSDK 的 JDK Home 位于 <archive>/Contents/Home，需比 Linux/Windows 多下探两层。
            val extractedRoot = extractDir.walkTopDown()
                .maxDepth(4)
                .firstOrNull { File(it, "release").isFile && File(it, "bin/$javaBinary").isFile }
                ?: error("JBR 压缩包中未找到 SDK 根目录: $archive")
            jbrSdkDir.deleteRecursively()
            jbrSdkDir.parentFile.mkdirs()
            runCatching {
                Files.move(extractedRoot.toPath(), jbrSdkDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }.getOrElse {
                Files.move(extractedRoot.toPath(), jbrSdkDir.toPath())
            }
            check(File(jbrSdkDir, "bin/$javaBinary").isFile) { "JBR SDK 解压失败: $jbrSdkDir" }
        }
    }
}

val desktopResourcesDir = layout.buildDirectory.dir("generated/desktop-resources")

// 随桌面包携带 JBR 许可、完整 legal/ 与 GPLv2 源码提供说明（见方案“许可证处理”）。
val prepareDesktopResources = tasks.register<Sync>("prepareDesktopResources") {
    group = "compose desktop"
    description = "生成桌面包第三方声明、JBR 法律文件与源码提供说明"
    into(desktopResourcesDir)
    from(layout.projectDirectory.dir("resources/common")) {
        into("common")
    }
    from(jbrSdkDir) {
        include("legal/**")
        into("common/licenses/JBR")
    }
    if (explicitJbrHome == null) dependsOn("prepareJbrSdk")
    doFirst {
        // JBR 自带的 legal 文件是只读的；Sync 覆盖只读目标会失败，先清理上一轮产物。
        desktopResourcesDir.get().asFile.deleteRecursively()
    }
    doLast {
        val resourcesDir = desktopResourcesDir.get().asFile
        val legalDir = resourcesDir.resolve("common/licenses/JBR")
        legalDir.mkdirs()
        // JBR 归档中的模块法律文件是指向 java.base 的符号链接；Gradle tarTree 提取后变成 0 字节。
        // 按实际指向补齐内容，避免发行包里出现空 LICENSE/ASSEMBLY_EXCEPTION。
        val sharedLegalDir = legalDir.resolve("legal/java.base")
        for (name in listOf("LICENSE", "ASSEMBLY_EXCEPTION", "ADDITIONAL_LICENSE_INFO")) {
            val shared = sharedLegalDir.resolve(name)
            if (!shared.isFile || shared.length() == 0L) continue
            val bytes = shared.readBytes()
            legalDir.resolve("legal").listFiles()?.forEach { moduleDir ->
                if (moduleDir.isDirectory && moduleDir != sharedLegalDir) {
                    val target = moduleDir.resolve(name)
                    if (!target.isFile || target.length() == 0L) {
                        target.writeBytes(bytes)
                    }
                }
            }
        }
        // 源文件从 JBR SDK 继承只读权限；改为普通的 0644 文件，保证后续 Sync 覆盖不会失败。
        resourcesDir.walkTopDown().filter { it.isFile }.forEach { file ->
            runCatching {
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-r--r--"))
            }.onFailure { file.setWritable(true, false) }
        }
        legalDir.resolve("JBR-SOURCE-OFFER.txt").writeText(
            """
            |Aluer ServerUtility - JetBrains Runtime source code offer
            |
            |Aluer ServerUtility distributes an unmodified JetBrains Runtime (JBR) binary built from
            |the official JetBrains Runtime SDK for Java 21, version $jbrVersion ($jbrBuild),
            |trimmed with jlink for the application runtime image.
            |
            |JBR is derived from OpenJDK and is distributed under the GNU General Public License
            |version 2 with the OpenJDK Assembly Exception / Classpath Exception. The complete JBR
            |and third-party legal notices are included under legal/ in this directory.
            |
            |Corresponding source: the exact JBR source tree, OpenJDK sources and build scripts are
            |available from JetBrains at:
            |https://github.com/JetBrains/JetBrainsRuntime/releases/tag/jbr-release-${jbrVersion}${jbrBuild}
            |
            |Written offer: for at least three years from the date this binary distribution is
            |released, the Aluer project will provide a complete machine-readable copy of the
            |corresponding source code for this JBR build, for no charge beyond the cost of
            |physically performing the source distribution. Requests can be made through the
            |project issue tracker:
            |https://github.com/peijundev/Aluer/issues
            |
            |No JBR source files have been modified by Aluer. The jlink module list used by the
            |build is recorded in desktop-app/build.gradle.kts.
            |""".trimMargin() + "\n",
        )
    }
}

tasks.configureEach {
    if (name.startsWith("prepareAppResources")) {
        dependsOn(prepareDesktopResources)
        doFirst {
            (this as? Sync)?.destinationDir?.deleteRecursively()
        }
    } else if (name.startsWith("createDistributable") || name.startsWith("package")) {
        dependsOn(prepareDesktopResources)
    }
}

// Compose 的 jlink/checkRuntime 任务不把 javaHome 路径当作可追踪输入；显式加入 SDK 路径与校验值，
// 避免切换 JBR 版本后错误复用旧的裁剪运行时。
tasks.configureEach {
    if (name.startsWith("checkRuntime") ||
        name.startsWith("createRuntimeImage") ||
        name.startsWith("createDistributable") ||
        name.startsWith("package") ||
        name.startsWith("runDistributable")
    ) {
        inputs.property("aluerJbrSdkDir", jbrSdkDir.absolutePath)
        inputs.property("aluerJbrChecksum", jbrChecksum)
    }
}

// Compose 的 checkRuntime / jlink / package 任务都使用 javaHome；在 jpackage 之前准备 JBR。
if (explicitJbrHome == null) {
    tasks.configureEach {
        if (name.startsWith("checkRuntime") ||
            name.startsWith("createRuntimeImage") ||
            name.startsWith("createDistributable") ||
            name.startsWith("package") ||
            name.startsWith("runDistributable") ||
            name.startsWith("suggestRuntimeModules")
        ) {
            dependsOn("prepareJbrSdk")
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.aluer.desktop.app.DesktopEntrypointKt"
        javaHome = jbrSdkDir.absolutePath
        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
        )

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "Aluer"
            packageVersion = project.version.toString()
            description = "Aluer ServerUtility desktop"
            vendor = "Aluer"
            copyright = "Copyright © 2026 Aluer contributors"
            licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE"))
            appResourcesRootDir.set(desktopResourcesDir)

            // 不依赖 Compose 自动推导模块；suggestModules 只作为补充手段。
            // 覆盖 Spring Boot、HTTP/SSE、TLS、JNDI、日志、Compose/Swing 与文件系统。
            modules = arrayListOf(
                "java.base",
                "java.compiler",
                "java.datatransfer",
                "java.desktop",
                "java.instrument",
                "java.logging",
                "java.management",
                "java.management.rmi",
                "java.naming",
                "java.net.http",
                "java.prefs",
                "java.rmi",
                "java.scripting",
                "java.security.jgss",
                "java.security.sasl",
                "java.sql",
                "java.transaction.xa",
                "java.xml",
                "java.xml.crypto",
                "jdk.charsets",
                "jdk.crypto.ec",
                "jdk.localedata",
                "jdk.management",
                "jdk.naming.dns",
                "jdk.naming.rmi",
                "jdk.unsupported",
                "jdk.zipfs",
            )

            linux {
                packageName = "aluer"
                packageVersion = project.version.toString()
                menuGroup = "Development"
                appCategory = "Development"
                shortcut = true
                debMaintainer = "Aluer"
                rpmLicenseType = "GPLv3"
                iconFile.set(project.file("icons/aluer.png"))
            }
            windows {
                packageVersion = project.version.toString()
                menuGroup = "Aluer"
                shortcut = true
                perUserInstall = true
                dirChooser = true
                upgradeUuid = "491d9d1a-0179-4647-9547-90433e2453c2"
                iconFile.set(project.file("icons/aluer.ico"))
            }
            macOS {
                packageName = "Aluer"
                packageVersion = project.version.toString()
                packageBuildVersion = project.version.toString()
                bundleID = "com.aluer.serverutility"
                dockName = "Aluer"
                appCategory = "public.app-category.utilities"
                iconFile.set(project.file("icons/aluer.icns"))
                entitlementsFile.set(project.file("mac/entitlements.plist"))
                runtimeEntitlementsFile.set(project.file("mac/entitlements.plist"))
            }
        }
    }
}
