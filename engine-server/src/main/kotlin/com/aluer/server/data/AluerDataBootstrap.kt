package com.aluer.server.data

import com.aluer.paths.AluerPaths
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * 启动早期数据目录准备与旧数据迁移。
 *
 * <p>WHY：必须在 Spring Boot / Logback 初始化之前完成，供 `logback.xml`、
 * `application.yml` 与所有 Store 通过 `aluer.data.dir` 系统属性解析统一路径。</p>
 *
 * <ul>
 *   <li>数据/配置/日志/缓存/环境 Profile/托管 Java 等全部位于 `<AluerDir>/data`；</li>
 *   <li>Paper 实例目录位于 `<AluerDir>/server/<instanceId>`；</li>
 *   <li>首次启动把旧 `~/.aluer` 中已知文件复制到新目录（不删除旧目录），
 *       并把旧默认服务端目录移动到 `server/default`。</li>
 * </ul>
 */
object AluerDataBootstrap {
    private const val MIGRATION_MARKER = ".migrated-from-legacy"
    private const val LEGACY_SELFHOST_FILE = "selfhost.json"

    @JvmStatic
    fun prepare() {
        val baseDir = AluerPaths.baseDir()
        val dataDir = AluerPaths.dataDirPath(baseDir)
        System.setProperty(AluerPaths.HOME_PROPERTY, baseDir.toString())
        System.setProperty(AluerPaths.DATA_DIR_PROPERTY, dataDir.toString())

        ensureDirectories(dataDir, AluerPaths.serverRoot(baseDir))

        val legacyHome = AluerPaths.defaultUserHome()?.resolve(".aluer") ?: return
        if (legacyHome == baseDir || legacyHome == dataDir) return
        migrateLegacy(baseDir, dataDir, legacyHome, AluerPaths.serverRoot(baseDir)) { message ->
            println("[Aluer] $message")
        }
    }

    /** 确保统一数据布局所需的目录存在。 */
    @JvmStatic
    fun ensureDirectories(dataDir: Path, serverRoot: Path) {
        val dirs = listOf(
            dataDir,
            dataDir.resolve("config"),
            dataDir.resolve("state"),
            dataDir.resolve("logs"),
            dataDir.resolve("cache"),
            dataDir.resolve("envs"),
            dataDir.resolve("java"),
            dataDir.resolve("runtime"),
            dataDir.resolve("reports"),
            dataDir.resolve("plugins"),
            dataDir.resolve("shell"),
            dataDir.resolve("npm-cache"),
            serverRoot,
        )
        for (dir in dirs) {
            runCatching { Files.createDirectories(dir) }
        }
    }

    /**
     * 把旧 `~/.aluer` 数据迁移到 `<AluerDir>/data`，并迁移旧默认服务端目录到 `<AluerDir>/server/default`。
     *
     * @return 是否执行了迁移（旧目录不存在或已完成迁移时返回 false）
     */
    @JvmStatic
    @JvmOverloads
    fun migrateLegacy(
        baseDir: Path,
        dataDir: Path,
        legacyHome: Path,
        serverRoot: Path,
        log: (String) -> Unit = {},
    ): Boolean {
        if (!Files.isDirectory(legacyHome)) return false
        val marker = dataDir.resolve(MIGRATION_MARKER)
        if (Files.exists(marker)) return false

        ensureDirectories(dataDir, serverRoot)
        var migratedAny = false

        // 1) 旧 ~/.aluer 下的已知文件与目录（日志目录跳过并提示，避免搬动大文件）
        val files = listOf(
            "desktop-settings.json",
            "onboarding.json",
            "logging.json",
            LEGACY_SELFHOST_FILE,
        )
        for (name in files) {
            val source = legacyHome.resolve(name)
            val target = dataDir.resolve(name)
            if (Files.isRegularFile(source) && !Files.exists(target)) {
                runCatching {
                    Files.createDirectories(target.parent)
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
                    restrictFile(target)
                    migratedAny = true
                }.onSuccess { log("已迁移旧数据文件: $source -> $target") }
                    .onFailure { log("迁移旧数据文件失败: $source ($it)") }
            }
        }
        for (dirName in listOf("cache", "envs", "runtime")) {
            val source = legacyHome.resolve(dirName)
            val target = dataDir.resolve(dirName)
            if (Files.isDirectory(source)) {
                val copied = copyDirectoryIfMissing(source, target)
                if (copied > 0) {
                    migratedAny = true
                    log("已迁移旧数据目录: $source -> $target（$copied 个文件）")
                }
            }
        }
        if (Files.isDirectory(legacyHome.resolve("logs"))) {
            log("旧日志目录 ${legacyHome.resolve("logs")} 未自动复制；确认新目录运行正常后可手动删除旧 ~/.aluer")
        }

        // 2) 旧默认服务端目录 → <base>/server/default
        val defaultTarget = serverRoot.resolve(AluerPaths.DEFAULT_INSTANCE_ID)
        val legacyServerCandidates = listOf(
            legacyHome.parent?.resolve("aluer-server"),
            baseDir.resolve("aluer-server"),
            baseDir.resolve("dist").resolve("aluer-server"),
        ).filterNotNull().distinct()
        for (candidate in legacyServerCandidates) {
            if (!Files.isDirectory(candidate)) continue
            if (Files.exists(defaultTarget)) {
                log("检测到旧服务端目录 $candidate，但 $defaultTarget 已存在，保持现状（可手动清理旧目录）")
            } else {
                val moved = moveOrCopyDirectory(candidate, defaultTarget)
                if (moved) {
                    migratedAny = true
                    log("已迁移旧默认服务端目录: $candidate -> $defaultTarget")
                    rewriteLegacySelfhostServerDir(
                        dataDir.resolve(LEGACY_SELFHOST_FILE),
                        candidate,
                        defaultTarget,
                    )
                } else {
                    log("迁移旧服务端目录失败: $candidate（保留原位，可在服务端管理页手动迁移）")
                }
            }
            break
        }

        runCatching {
            Files.writeString(marker, "migratedAt=${System.currentTimeMillis()}\nlegacyHome=$legacyHome\n")
            restrictFile(marker)
        }
        if (migratedAny) {
            log("旧数据迁移完成，新数据目录: $dataDir；确认无误后可删除旧目录 $legacyHome")
        }
        return migratedAny
    }

    /** 把旧单实例 selfhost.json 中的 serverDir 替换为迁移后的新路径（JSON 文本安全更新）。 */
    private fun rewriteLegacySelfhostServerDir(stateFile: Path, oldDir: Path, newDir: Path) {
        if (!Files.isRegularFile(stateFile)) return
        runCatching {
            val mapper = ObjectMapper()
            val root = mapper.readTree(Files.readString(stateFile))
            if (root is ObjectNode) {
                val current = root.path("serverDir").asText("")
                if (current.isNotBlank() &&
                    Path.of(current).toAbsolutePath().normalize() == oldDir.toAbsolutePath().normalize()
                ) {
                    root.put("serverDir", newDir.toAbsolutePath().normalize().toString())
                    val tmp = stateFile.resolveSibling("${stateFile.fileName}.migration.tmp")
                    Files.writeString(tmp, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n")
                    restrictFile(tmp)
                    try {
                        Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING)
                    }
                    restrictFile(stateFile)
                }
            }
        }
    }

    private fun copyDirectoryIfMissing(source: Path, target: Path): Int {
        var copied = 0
        runCatching {
            Files.walk(source).use { stream ->
                stream.forEach { path ->
                    val relative = source.relativize(path)
                    val dest = target.resolve(relative.toString())
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(dest)
                    } else if (Files.isRegularFile(path) && !Files.exists(dest)) {
                        Files.createDirectories(dest.parent)
                        Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING)
                        copied++
                    }
                }
            }
        }
        return copied
    }

    private fun moveOrCopyDirectory(source: Path, target: Path): Boolean {
        return runCatching {
            Files.createDirectories(target.parent)
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                try {
                    Files.move(source, target)
                } catch (_: Exception) {
                    copyDirectoryIfMissing(source, target)
                    if (!Files.exists(target.resolve(".copy-incomplete")) && Files.isDirectory(target)) {
                        // 复制成功；保留源目录供用户确认后清理
                    }
                }
            }
            Files.isDirectory(target)
        }.getOrDefault(false)
    }

    private fun restrictFile(path: Path) {
        runCatching {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
        }
    }
}
