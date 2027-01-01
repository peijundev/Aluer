package com.aluer.bedrock.common

import com.aluer.paths.AluerPaths
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import com.aluer.protocol.setup.JavaRuntimeDto
import com.aluer.selfhost.JavaRuntimeDetector
import com.aluer.selfhost.ManagedJavaRuntimeManager
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * BE Java 目标（Nukkit / Endlink）复用的 Java 运行时供应器。
 *
 * <p>系统来源复用 [JavaRuntimeDetector]，托管来源复用 [ManagedJavaRuntimeManager]（Temurin），
 * 与 JE 自托管共用探测/下载能力，但运行时目录、实例字段与能力声明保持 BE 独立。</p>
 */
class BedrockJavaRuntimeProvisioner(
    private val runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    cacheDir: Path = AluerPaths.cacheDir().resolve("runtimes"),
    private val minMajor: Int,
    private val autoProvision: Boolean = true,
    private val detector: () -> List<JavaRuntimeDto> = { JavaRuntimeDetector.detect() },
    private val manager: ManagedJavaRuntimeManager = ManagedJavaRuntimeManager(
        javaRoot = runtimeStoreRoot.resolve("java"),
        cacheDir = cacheDir.resolve("java"),
        autoProvision = autoProvision,
    ),
) : RuntimeProvisioner {
    override val kind: String = RuntimeKinds.JAVA
    override val defaultVersion: String = minMajor.toString()

    override fun listSystem(): List<RuntimeCandidate> =
        detector().filter { !it.managed }.map { toCandidate(it, RuntimeSources.SYSTEM) }
            .sortedWith(compareByDescending<RuntimeCandidate> { it.usable }.thenByDescending { versionMajor(it.version) })

    override fun listManaged(): List<RuntimeCandidate> =
        manager.detectManagedRuntimes().map { toCandidate(it, RuntimeSources.MANAGED) }
            .sortedWith(compareByDescending<RuntimeCandidate> { it.usable }.thenByDescending { versionMajor(it.version) })

    override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate {
        val requested = version.trim().takeIf { it.isNotEmpty() }?.let { versionMajor(it) } ?: minMajor
        val feature = maxOf(requested, minMajor)
        val locksDir = runtimeStoreRoot.resolve("java").resolve(".locks")
        Files.createDirectories(locksDir)
        val lockFile = locksDir.resolve("java-$feature-${context.host.os}-${context.host.arch}.lock")
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                listManaged().firstOrNull { it.usable && versionMajor(it.version) == feature }?.let { return it }
                val runtime = manager.provision(
                    featureVersion = feature,
                    progress = { downloaded, total -> context.progress.invoke(progressPercent(downloaded, total), "下载 Java $feature 运行时") },
                    log = context.log,
                    cancel = context.cancel,
                )
                val candidate = toCandidate(runtime, RuntimeSources.MANAGED)
                if (!candidate.usable) {
                    throw BedrockRuntimeException("托管 Java $feature 校验失败：${candidate.issues.joinToString("；")}")
                }
                return candidate
            }
        }
    }

    override fun buildFromSource(context: ProvisionContext): RuntimeCandidate {
        throw BedrockRuntimeException("Java 运行时不提供源码构建配方；请使用系统 JDK 或受管 Temurin 运行时")
    }

    private fun toCandidate(dto: JavaRuntimeDto, source: String): RuntimeCandidate {
        val major = dto.majorVersion.takeIf { it > 0 } ?: versionMajor(dto.version)
        val usable = major >= minMajor
        val issues = if (usable) emptyList() else listOf("需要 Java $minMajor 及以上，当前为 ${dto.version.ifBlank { "未知版本" }}")
        return RuntimeCandidate(
            kind = RuntimeKinds.JAVA,
            version = dto.version.ifBlank { major.toString() },
            path = dto.path,
            source = source,
            managed = dto.managed || source == RuntimeSources.MANAGED,
            usable = usable,
            summary = "Java ${dto.version.ifBlank { major.toString() }}" + (dto.vendor.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
            issues = issues,
        )
    }

    companion object {
        fun versionMajor(raw: String): Int =
            JavaRuntimeDetector.parseMajorVersion(raw) ?: raw.filter(Char::isDigit).take(2).toIntOrNull() ?: 0

        fun progressPercent(downloaded: Long, total: Long): Int {
            if (total <= 0L) return 0
            return ((downloaded.coerceAtLeast(0L) * 100L) / total).coerceIn(0L, 100L).toInt()
        }
    }
}
