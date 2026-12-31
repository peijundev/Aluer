package com.aluer.selfhost

import com.aluer.protocol.setup.JavaRuntimeDto
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * 本地 Java 运行时探测。
 *
 * 扫描当前 JVM、JAVA_HOME、常见 JDK 目录与 PATH，读取 `release` 文件或执行 `java -version`
 * 获取主版本号，用于判断 Paper 版本的最低 Java 要求是否满足。
 */
object JavaRuntimeDetector {

    fun detect(): List<JavaRuntimeDto> {
        val candidates = LinkedHashSet<Path>()
        val executableName = if (isWindows()) "java.exe" else "java"

        val javaHome = System.getProperty("java.home")?.trim().orEmpty()
        if (javaHome.isNotEmpty()) {
            candidates.add(Path.of(javaHome, "bin", executableName))
            // 在 JDK 中 java.home 可能指向 jre 子目录
            val parent = Path.of(javaHome).parent
            if (parent != null) {
                candidates.add(parent.resolve("bin").resolve(executableName))
            }
        }
        val envJavaHome = System.getenv("JAVA_HOME")?.trim().orEmpty()
        if (envJavaHome.isNotEmpty()) {
            candidates.add(Path.of(envJavaHome, "bin", executableName))
        }

        val rootPaths = linkedSetOf(
            "/usr/lib/jvm",
            "/usr/lib64/jvm",
            "/usr/java",
            "/opt/java",
            "/opt/jdk",
            "/opt/jdks",
            "/Library/Java/JavaVirtualMachines",
        )
        val userHome = System.getProperty("user.home")?.trim().orEmpty()
        if (userHome.isNotEmpty()) {
            rootPaths += "$userHome/.jdks"
            rootPaths += "$userHome/.sdkman/candidates/java"
            rootPaths += "$userHome/.jenv/versions"
        }
        if (isWindows()) {
            val vendorDirs = listOf(
                "Java",
                "Eclipse Adoptium",
                "Microsoft",
                "Zulu",
                "BellSoft",
                "Amazon Corretto",
                "AdoptOpenJDK",
                "Temurin",
            )
            listOfNotNull(System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)"), System.getenv("ProgramW6432"))
                .filter { it.isNotBlank() }
                .flatMap { base -> vendorDirs.map { vendor -> Path.of(base, vendor).toString() } }
                .forEach { rootPaths += it }
            System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { local ->
                rootPaths += Path.of(local, "Programs", "Eclipse Adoptium").toString()
                rootPaths += Path.of(local, "Programs", "Microsoft", "jdk").toString()
            }
        }
        val layoutRoots = rootPaths.map { Path.of(it) }.filter { Files.isDirectory(it) }

        for (root in layoutRoots) {
            // 某些目录本身就是一个 JAVA_HOME（如 /opt/java）
            candidates.add(root.resolve("bin").resolve(executableName))
            candidates.add(root.resolve("Contents/Home/bin").resolve(executableName))
            runCatching {
                Files.list(root).use { stream ->
                    stream.forEach { child ->
                        candidates.add(child.resolve("bin").resolve(executableName))
                        candidates.add(child.resolve("Contents/Home/bin").resolve(executableName))
                    }
                }
            }
        }

        // PATH 中的 java（可能解析到系统默认运行时）
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparator)) {
            if (dir.isBlank()) continue
            candidates.add(Path.of(dir, executableName))
        }

        val results = LinkedHashMap<String, JavaRuntimeDto>()
        for (candidate in candidates) {
            if (!Files.isRegularFile(candidate) || !Files.isExecutable(candidate)) continue
            val normalized = runCatching { candidate.toRealPath() }.getOrElse { candidate.toAbsolutePath().normalize() }
            val key = normalized.toString()
            if (results.containsKey(key)) continue
            val info = inspectRuntime(candidate) ?: continue
            results[key] = info
        }

        // 兜底：至少包含当前运行引擎的 JVM
        if (results.isEmpty()) {
            val fallbackPath = if (javaHome.isNotEmpty()) Path.of(javaHome, "bin", executableName).toString() else executableName
            results[fallbackPath] = JavaRuntimeDto(
                majorVersion = Runtime.version().feature(),
                path = fallbackPath,
                version = Runtime.version().toString(),
                vendor = System.getProperty("java.vendor").orEmpty(),
            )
        }

        return results.values.sortedWith(compareByDescending<JavaRuntimeDto> { it.majorVersion }.thenBy { it.path })
    }

    /** 解析 `java -version` 或 `release` 中的版本号为主版本号（1.8.x → 8）。 */
    fun parseMajorVersion(raw: String?): Int? {
        val text = raw?.trim()?.trim('"') ?: return null
        if (text.isEmpty()) return null
        val match = Regex("""^(?:1\.)?(\d+)""").find(text) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        if (match.value.startsWith("1.") && major == 1) {
            // 形如 1.8.0_392 的旧版本，真实主版本为 8
            val second = Regex("""^1\.(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            return second ?: major
        }
        return major
    }

    private fun inspectRuntime(javaExecutable: Path): JavaRuntimeDto? {
        val home = javaExecutable.toAbsolutePath().normalize().parent?.parent
        val releaseFile = home?.resolve("release")
        var versionText: String? = null
        var vendor = ""
        if (releaseFile != null && Files.isRegularFile(releaseFile)) {
            val content = runCatching { Files.readString(releaseFile) }.getOrNull()
            if (content != null) {
                versionText = Regex("""(?m)^JAVA_VERSION="?([^"\r\n]+)"?""").find(content)?.groupValues?.getOrNull(1)
                vendor = Regex("""(?m)^IMPLEMENTOR="?([^"\r\n]+)"?""").find(content)?.groupValues?.getOrNull(1).orEmpty()
            }
        }
        if (versionText.isNullOrBlank()) {
            versionText = runJavaVersion(javaExecutable)
        }
        val major = parseMajorVersion(versionText) ?: return null
        return JavaRuntimeDto(
            majorVersion = major,
            path = javaExecutable.toAbsolutePath().normalize().toString(),
            version = versionText.orEmpty(),
            vendor = vendor,
        )
    }

    private fun runJavaVersion(javaExecutable: Path): String? {
        return runCatching {
            val process = ProcessBuilder(javaExecutable.toString(), "-version")
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                process.destroyForcibly()
            }
            output.lineSequence().firstOrNull { it.contains("version") }?.let { line ->
                Regex("""version\s+"([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
            }
        }.getOrNull()
    }

    /** 判断给定 Java 可执行文件是否满足最低版本要求（尽量不依赖执行外部进程）。 */
    fun isCompatible(javaPath: String, requiredMajor: Int): Boolean {
        if (javaPath.isBlank()) return false
        val path = runCatching { Path.of(javaPath) }.getOrNull() ?: return false
        if (!Files.isRegularFile(path)) return false
        val home = path.toAbsolutePath().normalize().parent?.parent
        val releaseFile = home?.resolve("release")
        val releaseContent = if (releaseFile != null && Files.isRegularFile(releaseFile)) {
            runCatching { Files.readString(releaseFile) }.getOrNull()
        } else null
        val version = releaseContent?.let {
            Regex("""(?m)^JAVA_VERSION="?([^"\r\n]+)"?""").find(it)?.groupValues?.getOrNull(1)
        } ?: runJavaVersion(path) ?: return false
        val major = parseMajorVersion(version) ?: return false
        return major >= requiredMajor
    }

    /** 返回给定 Java 可执行文件的主版本号；无法识别返回 null。 */
    fun detectMajorVersion(javaPath: String): Int? {
        if (javaPath.isBlank()) return null
        val path = runCatching { Path.of(javaPath) }.getOrNull() ?: return null
        if (!Files.isRegularFile(path)) return null
        val home = path.toAbsolutePath().normalize().parent?.parent
        val releaseFile = home?.resolve("release")
        val version = if (releaseFile != null && Files.isRegularFile(releaseFile)) {
            runCatching { Files.readString(releaseFile) }.getOrNull()
                ?.let { Regex("""(?m)^JAVA_VERSION="?([^"\r\n]+)"?""").find(it)?.groupValues?.getOrNull(1) }
        } else null
        return parseMajorVersion(version ?: runJavaVersion(path) ?: System.getProperty("java.version"))
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")
}
