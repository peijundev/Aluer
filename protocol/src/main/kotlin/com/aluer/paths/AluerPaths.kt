package com.aluer.paths

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Aluer 统一本地路径解析。
 *
 * <p>布局约定（全部位于 Aluer 所在目录内，删除目录即可完全清理）：</p>
 * <pre>
 * &lt;AluerDir&gt;/data/      配置、状态、日志、缓存、环境 Profile、托管 Java、报告等
 * &lt;AluerDir&gt;/server/    每个服务端实例一个子目录（&lt;instanceId&gt;/）
 * &lt;AluerDir&gt;/tools/     从主程序内嵌资源释放的 Agent 产物（Bukkit/Fabric/Forge/NeoForge）
 * </pre>
 *
 * <p>Aluer 所在目录解析优先级：显式 `aluer.home` 系统属性 / `ALUER_HOME` 环境变量 →
 * 打包桌面版使用各平台用户数据目录 → 运行 JAR 所在目录 → 当前工作目录（IDE/开发）→
 * 用户目录。数据目录可通过 `aluer.data.dir` 系统属性 / `ALUER_DATA_DIR` 环境变量单独覆盖。</p>
 *
 * <p>桌面原生包由入口设置 `aluer.packaged=true`。安装后的应用目录可能只读（Program Files、
 * Applications、签名 bundle），因此默认写入用户目录；需要便携布局时仍用 `ALUER_HOME` 显式指定。</p>
 */
object AluerPaths {
    const val HOME_PROPERTY = "aluer.home"
    const val DATA_DIR_PROPERTY = "aluer.data.dir"
    const val HOME_ENV = "ALUER_HOME"
    const val DATA_DIR_ENV = "ALUER_DATA_DIR"
    const val PACKAGED_PROPERTY = "aluer.packaged"
    const val DATA_DIR_NAME = "data"
    const val SERVER_DIR_NAME = "server"
    const val TOOLS_DIR_NAME = "tools"
    const val TOOLS_DIR_PROPERTY = "aluer.tools.dir"
    const val TOOLS_DIR_ENV = "ALUER_TOOLS_DIR"
    const val DEFAULT_INSTANCE_ID = "default"
    const val APP_DIR_NAME = "Aluer"
    const val LINUX_APP_DIR_NAME = "aluer"

    /**
     * 解析 Aluer 基准目录。
     *
     * 未设置显式目录时：打包桌面版优先使用平台用户数据目录；从 JAR 运行时沿用
     * 运行 JAR 所在目录 → 当前工作目录 → 用户目录，取第一个可写候选。
     */
    @JvmStatic
    @JvmOverloads
    fun resolveAluerBaseDir(
        configuredHome: String? = configuredHomeFromEnvironment(),
        jarPath: Path? = detectRunningJar(),
        workingDir: Path = currentWorkingDir(),
        isWritable: (Path) -> Boolean = { isWritableLocation(it) },
        userHome: Path? = defaultUserHome(),
        packaged: Boolean = isPackaged(),
        osName: String = System.getProperty("os.name").orEmpty(),
        env: Map<String, String> = System.getenv(),
    ): Path {
        configuredHome?.trim()?.takeIf { it.isNotEmpty() }?.let { return normalize(Path.of(it)) }

        if (packaged) {
            packagedBaseDir(osName, env, userHome)?.let { return it }
        }

        val candidates = ArrayList<Path>()
        if (jarPath != null) {
            val jar = jarPath.toAbsolutePath().normalize()
            val jarDir = if (Files.isDirectory(jar)) jar else jar.parent
            if (jarDir != null) candidates.add(normalize(jarDir))
        }
        candidates.add(normalize(workingDir))
        if (userHome != null) candidates.add(normalize(userHome))
        if (candidates.isEmpty()) return normalize(workingDir)
        return candidates.firstOrNull { isWritable(it) } ?: candidates.first()
    }

    /** 打包桌面版默认写入的平台用户数据根目录（`<root>/data`、`<root>/server`、`<root>/tools`）。 */
    @JvmStatic
    fun packagedBaseDir(
        osName: String,
        env: Map<String, String>,
        userHome: Path?,
    ): Path? {
        val os = osName.lowercase()
        return when {
            os.contains("win") -> {
                val localAppData = envValue(env, "LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                    ?.let { Path.of(it) }
                    ?: userHome?.let { it.resolve("AppData").resolve("Local") }
                    ?: return null
                normalize(localAppData.resolve(APP_DIR_NAME))
            }
            os.contains("mac") || os.contains("darwin") -> {
                val home = userHome ?: return null
                normalize(home.resolve("Library").resolve("Application Support").resolve(APP_DIR_NAME))
            }
            else -> {
                val xdgDataHome = envValue(env, "XDG_DATA_HOME")?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { runCatching { Path.of(it) }.getOrNull() }
                    ?.takeIf { it.isAbsolute }
                val base = xdgDataHome ?: userHome?.let { it.resolve(".local").resolve("share") } ?: return null
                normalize(base.resolve(LINUX_APP_DIR_NAME))
            }
        }
    }

    /** 当前进程是否由桌面原生包入口启动。 */
    @JvmStatic
    fun isPackaged(
        property: String? = System.getProperty(PACKAGED_PROPERTY),
        env: Map<String, String> = System.getenv(),
    ): Boolean = property.isTruthy() || envValue(env, PACKAGED_PROPERTY)?.isTruthy() == true

    /** 当前 Aluer 基准目录（Aluer 所在目录或打包版的用户数据根）。 */
    @JvmStatic
    fun baseDir(): Path = resolveAluerBaseDir()

    /** 数据目录：优先显式系统属性/环境变量覆盖，否则 `<AluerDir>/data`。 */
    @JvmStatic
    fun dataDirPath(baseDir: Path = baseDir()): Path {
        val override = System.getProperty(DATA_DIR_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv(DATA_DIR_ENV)?.trim()?.takeIf { it.isNotEmpty() }
        if (override != null) return normalize(Path.of(override))
        return normalize(baseDir.resolve(DATA_DIR_NAME))
    }

    /** 以指定基准目录计算数据目录（忽略覆盖属性；测试/迁移使用）。 */
    @JvmStatic
    fun dataDirFor(baseDir: Path): Path = normalize(baseDir.resolve(DATA_DIR_NAME))

    /** 服务端实例根目录：`<AluerDir>/server`。 */
    @JvmStatic
    fun serverRoot(baseDir: Path = baseDir()): Path = normalize(baseDir.resolve(SERVER_DIR_NAME))

    /**
     * Agent 工具目录：默认 `<AluerDir>/tools`，可通过 `aluer.tools.dir` 系统属性或
     * `ALUER_TOOLS_DIR` 环境变量覆盖。主程序启动/部署时会把内嵌的 Agent 产物释放到此目录。
     */
    @JvmStatic
    fun toolsDir(baseDir: Path = baseDir()): Path {
        val override = System.getProperty(TOOLS_DIR_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv(TOOLS_DIR_ENV)?.trim()?.takeIf { it.isNotEmpty() }
        if (override != null) return normalize(Path.of(override))
        return normalize(baseDir.resolve(TOOLS_DIR_NAME))
    }

    /** 指定实例目录：`<AluerDir>/server/<instanceId>`。 */
    @JvmStatic
    fun instanceDir(instanceId: String, baseDir: Path = baseDir()): Path {
        require(instanceId.isNotBlank() && !instanceId.contains('/') && !instanceId.contains('\\') &&
            instanceId != "." && instanceId != "..") { "非法实例 ID: $instanceId" }
        return normalize(serverRoot(baseDir).resolve(instanceId))
    }

    @JvmStatic
    fun configFile(baseDir: Path = baseDir(), dataDir: Path = dataDirPath(baseDir)): Path =
        normalize(dataDir.resolve("config").resolve("aluer.yml"))

    @JvmStatic
    fun instancesStateFile(dataDir: Path = dataDirPath()): Path =
        normalize(dataDir.resolve("state").resolve("instances.json"))

    /** 服务模式自动生成/复用的 API 访问令牌文件（0600）。 */
    @JvmStatic
    fun serviceTokenFile(dataDir: Path = dataDirPath()): Path =
        normalize(dataDir.resolve("state").resolve("service-token"))

    @JvmStatic
    fun logsDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("logs"))

    @JvmStatic
    fun cacheDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("cache"))

    @JvmStatic
    fun envsDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("envs"))

    @JvmStatic
    fun managedJavaRoot(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("java"))

    @JvmStatic
    fun shellDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("shell"))

    @JvmStatic
    fun npmCacheDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("npm-cache"))

    @JvmStatic
    fun reportsDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("reports"))

    @JvmStatic
    fun pluginsDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("plugins"))

    @JvmStatic
    fun runtimeDir(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("runtime"))

    @JvmStatic
    fun desktopSettingsFile(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("desktop-settings.json"))

    @JvmStatic
    fun onboardingFile(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("onboarding.json"))

    @JvmStatic
    fun loggingStateFile(dataDir: Path = dataDirPath()): Path = normalize(dataDir.resolve("logging.json"))

    /** 读取显式配置的 Aluer 目录（系统属性优先于环境变量）。 */
    @JvmStatic
    fun configuredHomeFromEnvironment(): String? =
        System.getProperty(HOME_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv(HOME_ENV)?.trim()?.takeIf { it.isNotEmpty() }

    /** 检测当前进程是否从可执行 JAR 启动，返回该 JAR 路径；开发/IDE 运行返回 null。 */
    @JvmStatic
    fun detectRunningJar(): Path? {
        val location = runCatching {
            AluerPaths::class.java.protectionDomain?.codeSource?.location?.toURI()
        }.getOrNull()
        val codePath = location?.let { runCatching { Path.of(it) }.getOrNull() }
        if (codePath != null && Files.isRegularFile(codePath) && isJarFile(codePath)) {
            return codePath
        }
        val classpath = System.getProperty("java.class.path").orEmpty()
            .split(File.pathSeparator)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (classpath.size == 1) {
            val single = runCatching { Path.of(classpath[0]) }.getOrNull()
            if (single != null && Files.isRegularFile(single) && isJarFile(single)) return single
        }
        return null
    }

    /** 判断目录（或将要创建的最近父目录）是否可写。 */
    @JvmStatic
    fun isWritableLocation(path: Path): Boolean {
        val normalized = normalize(path)
        if (Files.exists(normalized)) {
            return Files.isDirectory(normalized) && Files.isWritable(normalized)
        }
        var parent = normalized.parent
        while (parent != null) {
            if (Files.exists(parent)) {
                return Files.isDirectory(parent) && Files.isWritable(parent)
            }
            parent = parent.parent
        }
        return false
    }

    /** 默认用户目录（仅作为最终回退与兼容扫描使用）。 */
    @JvmStatic
    fun defaultUserHome(): Path? =
        System.getProperty("user.home")?.takeIf { it.isNotBlank() }?.let { normalize(Path.of(it)) }

    private fun currentWorkingDir(): Path =
        normalize(Path.of(System.getProperty("user.dir")?.takeIf { it.isNotBlank() } ?: "."))

    private fun isJarFile(path: Path): Boolean =
        path.fileName?.toString()?.endsWith(".jar", ignoreCase = true) == true

    private fun envValue(env: Map<String, String>, key: String): String? =
        env[key] ?: env.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

    private fun String?.isTruthy(): Boolean {
        val value = this?.trim()?.lowercase() ?: return false
        return value == "1" || value == "true" || value == "yes" || value == "on"
    }

    private fun normalize(path: Path): Path = path.toAbsolutePath().normalize()
}
