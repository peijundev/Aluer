package com.aluer.deploy

import com.aluer.paths.AluerPaths
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** 主程序内嵌的单条 Agent 产物描述（由 Gradle 构建时写入 `aluer/tools/agents.properties`）。 */
data class EmbeddedAgentEntry(
    val platform: String,
    val gameVersion: String,
    val fileName: String,
    val sha256: String,
    val sizeBytes: Long,
)

/** 内嵌 Agent 产物释放结果。 */
data class EmbeddedAgentExtractReport(
    val toolsDir: Path,
    val extracted: List<Path> = emptyList(),
    val skipped: List<Path> = emptyList(),
    val errors: List<String> = emptyList(),
)

/**
 * 从主程序 JAR 内嵌资源中释放 Agent 产物到 `<AluerDir>/tools/`。
 *
 * <p>主程序发布产物只有一个 `aluer-serverutility.jar`，其中通过 `aluer/tools/agents.properties`
 * 描述 Bukkit/Fabric/Forge/NeoForge Agent 产物及其 SHA-256；程序启动或部署 Agent 时自动释放，
 * 已存在且哈希一致的文件不会重复写入。释放过程原子替换并限制文件权限，失败不会阻止主程序启动。</p>
 */
object EmbeddedAgentExtractor {
    const val RESOURCE_DIR: String = "aluer/tools"
    const val MANIFEST_FILE: String = "agents.properties"

    private val logger = LoggerFactory.getLogger(EmbeddedAgentExtractor::class.java)
    private val ensuredDirs = ConcurrentHashMap.newKeySet<Path>()

    private fun defaultLoader(): (String) -> InputStream? = { path ->
        EmbeddedAgentExtractor::class.java.classLoader?.getResourceAsStream(path)
    }

    /** 读取内嵌清单；清单不存在时返回空列表（开发/单元测试环境无内嵌资源）。 */
    fun embeddedEntries(resourceLoader: (String) -> InputStream? = defaultLoader()): List<EmbeddedAgentEntry> {
        val stream = resourceLoader("$RESOURCE_DIR/$MANIFEST_FILE") ?: return emptyList()
        val props = Properties()
        stream.use { props.load(it) }
        val count = props.getProperty("agents.count")?.trim()?.toIntOrNull() ?: 0
        val entries = ArrayList<EmbeddedAgentEntry>()
        for (index in 0 until count) {
            val prefix = "agent.$index."
            val platform = props.getProperty(prefix + "platform")?.trim().orEmpty()
            val fileName = props.getProperty(prefix + "fileName")?.trim().orEmpty()
            if (platform.isEmpty() || fileName.isEmpty()) continue
            entries.add(
                EmbeddedAgentEntry(
                    platform = platform,
                    gameVersion = props.getProperty(prefix + "gameVersion")?.trim().orEmpty(),
                    fileName = fileName,
                    sha256 = props.getProperty(prefix + "sha256")?.trim()?.lowercase().orEmpty(),
                    sizeBytes = props.getProperty(prefix + "size")?.trim()?.toLongOrNull() ?: 0L,
                ),
            )
        }
        return entries
    }

    /** 释放一次；同一 JVM 内按目标目录去重，避免每次解析 Agent 路径都重复校验。 */
    fun ensureExtracted(
        toolsDir: Path = AluerPaths.toolsDir(),
        resourceLoader: (String) -> InputStream? = defaultLoader(),
    ): EmbeddedAgentExtractReport {
        val normalized = toolsDir.toAbsolutePath().normalize()
        if (normalized in ensuredDirs) {
            return EmbeddedAgentExtractReport(toolsDir = normalized)
        }
        synchronized(this) {
            if (normalized in ensuredDirs) {
                return EmbeddedAgentExtractReport(toolsDir = normalized)
            }
            val report = extractAll(normalized, resourceLoader)
            if (report.errors.isEmpty()) {
                ensuredDirs.add(normalized)
            }
            return report
        }
    }

    /**
     * 释放全部内嵌 Agent 产物到 `toolsDir`（不依赖 Spring，便于测试与部署前主动调用）。
     */
    fun extractAll(
        toolsDir: Path = AluerPaths.toolsDir(),
        resourceLoader: (String) -> InputStream? = defaultLoader(),
    ): EmbeddedAgentExtractReport {
        val normalized = toolsDir.toAbsolutePath().normalize()
        val entries = embeddedEntries(resourceLoader)
        if (entries.isEmpty()) {
            return EmbeddedAgentExtractReport(toolsDir = normalized)
        }
        val extracted = ArrayList<Path>()
        val skipped = ArrayList<Path>()
        val errors = ArrayList<String>()
        try {
            Files.createDirectories(normalized)
        } catch (e: Exception) {
            return EmbeddedAgentExtractReport(
                toolsDir = normalized,
                errors = listOf("创建工具目录失败（$normalized）: ${e.message ?: e.javaClass.simpleName}"),
            )
        }
        for (entry in entries) {
            val fileName = entry.fileName
            if (!isSafeJarName(fileName)) {
                errors.add("拒绝非法 Agent 产物文件名: $fileName")
                continue
            }
            val target = normalized.resolve(fileName).normalize()
            if (target.parent != normalized) {
                errors.add("拒绝越界 Agent 产物路径: $fileName")
                continue
            }
            try {
                if (Files.isRegularFile(target) && entry.sha256.isNotEmpty() && sha256(target) == entry.sha256) {
                    writeSidecar(target, entry.sha256)
                    skipped.add(target)
                    continue
                }
                val resourcePath = "$RESOURCE_DIR/$fileName"
                val source = resourceLoader(resourcePath)
                if (source == null) {
                    errors.add("主程序内嵌资源缺失: $resourcePath")
                    continue
                }
                val tmp = normalized.resolve(".$fileName.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
                var size = 0L
                val digest = MessageDigest.getInstance("SHA-256")
                try {
                    source.use { input ->
                        Files.newOutputStream(tmp).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                size += read
                            }
                        }
                    }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (entry.sha256.isNotEmpty() && !actualHash.equals(entry.sha256, ignoreCase = true)) {
                        errors.add("内嵌 Agent 校验失败: $fileName（期望 ${entry.sha256.take(12)}…，实际 ${actualHash.take(12)}…）")
                        continue
                    }
                    if (entry.sizeBytes > 0 && size != entry.sizeBytes) {
                        errors.add("内嵌 Agent 大小不一致: $fileName（期望 ${entry.sizeBytes}，实际 $size）")
                        continue
                    }
                    try {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                    setReadablePermissions(target)
                    writeSidecar(target, actualHash)
                    extracted.add(target)
                    logger.info("已释放内嵌 Agent 产物: {} (sha256={})", target, actualHash.take(12))
                } finally {
                    runCatching { Files.deleteIfExists(tmp) }
                }
            } catch (e: Exception) {
                errors.add("释放内嵌 Agent 失败: $fileName（${e.message ?: e.javaClass.simpleName}）")
            }
        }
        if (errors.isNotEmpty()) {
            errors.forEach { logger.warn("{}", it) }
        }
        return EmbeddedAgentExtractReport(normalized, extracted, skipped, errors)
    }

    private fun isSafeJarName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == ".." || name.contains('/') || name.contains('\\')) return false
        if (name.contains('\u0000') || name.contains("..")) return false
        return Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,159}\\.jar$").matches(name)
    }

    private fun setReadablePermissions(target: Path) {
        runCatching {
            Files.setPosixFilePermissions(
                target,
                setOf(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                    java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                    java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                ),
            )
        }
    }

    private fun writeSidecar(target: Path, hash: String) {
        if (hash.isBlank()) return
        runCatching {
            Files.writeString(target.resolveSibling("${target.fileName}.sha256"), "$hash  ${target.fileName}\n")
        }
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Spring 启动时自动把主程序内嵌的 Agent 产物释放到 `<AluerDir>/tools/`。
 *
 * <p>即使 `serverguard.minecraft.auto-inject=false` 也会执行释放，方便用户手动取用；
 * 释放失败仅告警，不阻止引擎启动。</p>
 */
@Component
class EmbeddedAgentBootstrap {
    private val logger = LoggerFactory.getLogger(EmbeddedAgentBootstrap::class.java)

    @PostConstruct
    fun extractOnStartup() {
        val report = EmbeddedAgentExtractor.extractAll()
        if (report.extracted.isNotEmpty()) {
            logger.info(
                "已从主程序释放 {} 个内嵌 Agent 产物到 {}",
                report.extracted.size,
                report.toolsDir,
            )
        } else if (report.skipped.isNotEmpty()) {
            logger.debug("内嵌 Agent 产物已是最新（{} 个，目录 {}）", report.skipped.size, report.toolsDir)
        }
        report.errors.forEach { logger.warn("内嵌 Agent 产物释放告警: {}", it) }
    }
}
