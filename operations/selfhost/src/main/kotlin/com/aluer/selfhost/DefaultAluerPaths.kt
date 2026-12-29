package com.aluer.selfhost

import com.aluer.paths.AluerPaths
import java.nio.file.Path

/**
 * 兼容旧调用的默认路径解析委托。
 *
 * <p>实际路径规则统一由 [AluerPaths] 维护：Aluer 所在目录下的 `data/` 与 `server/`
 * 布局；默认服务端实例目录为 `<AluerDir>/server/default`。</p>
 */
object DefaultAluerPaths {
    const val INSTALL_DIR_NAME = "server"
    const val HOME_PROPERTY = AluerPaths.HOME_PROPERTY
    const val HOME_ENV = AluerPaths.HOME_ENV

    @JvmStatic
    fun resolveAluerBaseDir(
        configuredHome: String?,
        jarPath: Path?,
        workingDir: Path,
        isWritable: (Path) -> Boolean,
        userHome: Path? = AluerPaths.defaultUserHome(),
    ): Path = AluerPaths.resolveAluerBaseDir(
        configuredHome = configuredHome,
        jarPath = jarPath,
        workingDir = workingDir,
        isWritable = isWritable,
        userHome = userHome,
    )

    /** 在 Aluer 基准目录下返回默认实例目录 `<base>/server/default`。 */
    @JvmStatic
    fun defaultServerDir(baseDir: Path): String =
        AluerPaths.instanceDir(AluerPaths.DEFAULT_INSTANCE_ID, baseDir).toString()

    @JvmStatic
    fun defaultServerDir(
        configuredHome: String? = configuredHomeFromEnvironment(),
        jarPath: Path? = detectRunningJar(),
        workingDir: Path = Path.of(System.getProperty("user.dir", ".")),
        isWritable: (Path) -> Boolean = { AluerPaths.isWritableLocation(it) },
        userHome: Path? = AluerPaths.defaultUserHome(),
    ): String = defaultServerDir(
        resolveAluerBaseDir(
            configuredHome = configuredHome,
            jarPath = jarPath,
            workingDir = workingDir,
            isWritable = isWritable,
            userHome = userHome,
        )
    )

    @JvmStatic
    fun configuredHomeFromEnvironment(): String? = AluerPaths.configuredHomeFromEnvironment()

    @JvmStatic
    fun detectRunningJar(): Path? = AluerPaths.detectRunningJar()

    @JvmStatic
    fun isWritableLocation(path: Path): Boolean = AluerPaths.isWritableLocation(path)
}
