package com.aluer.server.hooks

import com.aluer.hooks.HookDefinition
import com.aluer.hooks.HookMode
import com.aluer.hooks.HookPoint
import com.aluer.hooks.HookPolicy
import com.aluer.hooks.HookRunRecord
import com.aluer.paths.AluerPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.springframework.stereotype.Component
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** 一次加载得到的 Hook 状态快照。 */
data class HookStateSnapshot(
    val definitions: List<HookDefinition> = emptyList(),
    val runs: List<HookRunRecord> = emptyList(),
)

@Serializable
private data class HookPolicyState(
    val mode: String = HookMode.SUGGEST_ONLY.name,
    val minConfidenceForAutoApply: Double = 0.88,
    val minSeverityForAutoApply: String = "high",
    val timeoutSeconds: Long = 45,
    val cooldownSeconds: Long = 30,
    val maxConcurrentRuns: Int = 2,
)

@Serializable
private data class HookDefinitionState(
    val id: String,
    val name: String,
    val point: String,
    val enabled: Boolean = true,
    val agentId: String = "",
    val promptTemplate: String = "",
    val policy: HookPolicyState = HookPolicyState(),
    val description: String = "",
    val updatedAt: Long = 0L,
)

@Serializable
private data class HookRunState(
    val id: String,
    val hookId: String,
    val point: String,
    val agentId: String,
    val sessionId: String? = null,
    val success: Boolean = false,
    val rawResponse: String = "",
    val structured: String? = null,
    val error: String? = null,
    val skippedReason: String? = null,
    val startedAt: Long = 0L,
    val durationMs: Long = 0L,
    val stopReason: String? = null,
)

@Serializable
private data class HookStateFile(
    val schemaVersion: Int = 1,
    val definitions: List<HookDefinitionState> = emptyList(),
    val runs: List<HookRunState> = emptyList(),
)

/**
 * Hook 定义与运行历史的持久化仓库。
 *
 * <p>WHY：HookService 原本把定义与最近运行记录放在内存里，进程重启后通过 REST/CLI 配置的
 * Hook 全部丢失。本仓库把两者写入 `<AluerDir>/data/state/hooks.json`（临时文件 + 原子替换 +
 * 0600），由 HookService 启动时加载、变更后落盘。</p>
 */
@Component
class HookStateRepository(
    val path: Path = AluerPaths.dataDirPath().resolve("state").resolve("hooks.json"),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 读取持久化状态；文件不存在返回空快照，文件损坏时返回失败结果由调用方决定降级策略。 */
    fun load(): Result<HookStateSnapshot> {
        if (!Files.isRegularFile(path)) return Result.success(HookStateSnapshot())
        return runCatching {
            val file = json.decodeFromString(HookStateFile.serializer(), Files.readString(path))
            HookStateSnapshot(
                definitions = file.definitions.mapNotNull { decodeDefinition(it) },
                runs = file.runs.mapNotNull { decodeRun(it) },
            )
        }
    }

    /** 原子写入定义与运行记录；`runs` 应按从旧到新的顺序传入。 */
    fun save(definitions: List<HookDefinition>, runs: List<HookRunRecord>) {
        val file = HookStateFile(
            definitions = definitions.map { encodeDefinition(it) },
            runs = runs.map { encodeRun(it) },
        )
        val absolute = path.toAbsolutePath().normalize()
        absolute.parent?.let {
            Files.createDirectories(it)
            runCatching { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rwx------")) }
        }
        val tmp = absolute.resolveSibling("${absolute.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, json.encodeToString(HookStateFile.serializer(), file) + "\n")
            runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
            try {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING)
            }
            runCatching { Files.setPosixFilePermissions(absolute, PosixFilePermissions.fromString("rw-------")) }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun encodeDefinition(definition: HookDefinition): HookDefinitionState = HookDefinitionState(
        id = definition.id,
        name = definition.name,
        point = definition.point.id,
        enabled = definition.enabled,
        agentId = definition.agentId,
        promptTemplate = definition.promptTemplate,
        policy = HookPolicyState(
            mode = definition.policy.mode.name,
            minConfidenceForAutoApply = definition.policy.minConfidenceForAutoApply,
            minSeverityForAutoApply = definition.policy.minSeverityForAutoApply,
            timeoutSeconds = definition.policy.timeoutSeconds,
            cooldownSeconds = definition.policy.cooldownSeconds,
            maxConcurrentRuns = definition.policy.maxConcurrentRuns,
        ),
        description = definition.description,
        updatedAt = definition.updatedAt,
    )

    private fun decodeDefinition(state: HookDefinitionState): HookDefinition? {
        val point = HookPoint.fromId(state.point) ?: return null
        val mode = runCatching { HookMode.valueOf(state.policy.mode) }.getOrDefault(HookMode.SUGGEST_ONLY)
        return HookDefinition(
            id = state.id,
            name = state.name,
            point = point,
            enabled = state.enabled,
            agentId = state.agentId,
            promptTemplate = state.promptTemplate,
            policy = HookPolicy(
                mode = mode,
                minConfidenceForAutoApply = state.policy.minConfidenceForAutoApply,
                minSeverityForAutoApply = state.policy.minSeverityForAutoApply,
                timeoutSeconds = state.policy.timeoutSeconds,
                cooldownSeconds = state.policy.cooldownSeconds,
                maxConcurrentRuns = state.policy.maxConcurrentRuns,
            ),
            description = state.description,
            updatedAt = state.updatedAt,
        )
    }

    private fun encodeRun(record: HookRunRecord): HookRunState = HookRunState(
        id = record.id,
        hookId = record.hookId,
        point = record.point.id,
        agentId = record.agentId,
        sessionId = record.sessionId,
        success = record.success,
        rawResponse = record.rawResponse,
        structured = record.structured?.toString(),
        error = record.error,
        skippedReason = record.skippedReason,
        startedAt = record.startedAt,
        durationMs = record.durationMs,
        stopReason = record.stopReason,
    )

    private fun decodeRun(state: HookRunState): HookRunRecord? {
        val point = HookPoint.fromId(state.point) ?: return null
        val structured: JsonObject? = state.structured?.let { raw ->
            runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        }
        return HookRunRecord(
            id = state.id,
            hookId = state.hookId,
            point = point,
            agentId = state.agentId,
            sessionId = state.sessionId,
            success = state.success,
            rawResponse = state.rawResponse,
            structured = structured,
            error = state.error,
            skippedReason = state.skippedReason,
            startedAt = state.startedAt,
            durationMs = state.durationMs,
            stopReason = state.stopReason,
        )
    }
}
