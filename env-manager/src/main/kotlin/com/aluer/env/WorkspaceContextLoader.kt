package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.WorkspaceConfig
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * 规则文件收集结果。
 *
 * WHY：ACP 会话启动时需要把工作区规则文件（CLAUDE.md / AGENTS.md 等）内容交给 Agent。
 * 规则文件可能被误写成超大日志或打包文件，因此载入时既记录存在性与真实大小，也记录
 * 是否因超过上限被截断，让 UI/日志能提示用户「规则文件过大」而不是静默吞掉内容。
 *
 * @property name Profile 中声明的原始规则文件名
 * @property path 解析后的绝对（或规范化）路径
 * @property exists 文件是否存在且为普通文件
 * @property sizeBytes 文件真实字节数；不存在时为 0
 * @property content 读取到的文本内容（已存在时）；超过上限时只包含前 [WorkspaceContextLoader] 限制的字节
 * @property truncated 是否因超过大小上限而被截断
 */
data class RuleFileEntry(
    val name: String,
    val path: Path,
    val exists: Boolean,
    val sizeBytes: Long,
    val content: String,
    val truncated: Boolean
)

/**
 * 供 ACP `session/new` 使用的会话上下文。
 *
 * WHY：ACP 协议的 session/new 参数需要 cwd、additionalDirectories、规则文件内容与 MCP 服务器
 * 配置。这里用专门的数据类固化字段，避免调用方在多处手工拼装 Map 时遗漏/写错键名。
 *
 * @property cwd 工作区根目录（绝对路径字符串）
 * @property additionalDirectories 校验通过的附加目录列表（绝对路径字符串）
 * @property ruleFiles 规则文件收集结果
 * @property mcpServers 已启用（enabled=true）的 MCP 服务器配置
 * @property readOnlyPaths 只读提示路径列表
 */
data class AcpSessionContext(
    val cwd: String,
    val additionalDirectories: List<String>,
    val ruleFiles: List<RuleFileEntry>,
    val mcpServers: List<McpServerConfig>,
    val readOnlyPaths: List<String> = emptyList()
)

/**
 * 工作区校验与上下文载入结果。
 *
 * @property cwd 解析后的 cwd；无法解析或未配置时为 null
 * @property additionalDirectories 校验通过的附加目录（绝对路径、存在且为目录）
 * @property ruleFiles 规则文件收集结果（按 Profile 声明顺序）
 * @property readOnlyPaths 解析成功且为绝对路径的只读路径
 * @property mcpServers 已启用的 MCP 服务器列表
 * @property errors 阻止会话创建的致命问题（cwd 非法/不存在、附加目录非法等）
 * @property warnings 非致命提示（规则文件缺失、规则文件过大、只读路径缺失等）
 */
data class WorkspaceContext(
    val cwd: Path?,
    val additionalDirectories: List<Path>,
    val ruleFiles: List<RuleFileEntry>,
    val readOnlyPaths: List<Path>,
    val mcpServers: List<McpServerConfig>,
    val errors: List<String>,
    val warnings: List<String>
) {
    /** 工作区是否通过校验（无致命错误）。 */
    val isValid: Boolean get() = errors.isEmpty()

    /**
     * 生成 ACP session/new 上下文。
     *
     * WHY：只有工作区校验通过时才生成上下文，避免把非法 cwd 传给 Agent 进程导致其
     * 在错误目录启动或直接崩溃；校验失败时由调用方根据 [errors] 展示原因。
     */
    fun toSessionContext(): AcpSessionContext? {
        val resolvedCwd = cwd ?: return null
        if (!isValid) return null
        return AcpSessionContext(
            cwd = resolvedCwd.toString(),
            additionalDirectories = additionalDirectories.map { it.toString() },
            ruleFiles = ruleFiles,
            mcpServers = mcpServers,
            readOnlyPaths = readOnlyPaths.map { it.toString() }
        )
    }
}

/**
 * 工作区上下文载入器。
 *
 * WHY：把「校验目录 + 读取规则文件 + 组装 ACP 会话上下文」集中在一处，且只做只读操作：
 * 1. cwd 必须是绝对路径且指向已存在目录（相对路径在不同进程工作目录下语义漂移，必须拒绝）；
 * 2. additionalDirectories 逐项校验，非法项记录到 errors 并排除出有效列表；
 * 3. 规则文件读取有字节上限，防止误选超大文件把整个进程内存吃满；
 * 4. MCP 服务器只保留 enabled=true 的项进入会话上下文，禁用项不应被 Agent 启动。
 */
class WorkspaceContextLoader(
    /** 单个规则文件最多读取的字节数；默认 256 KiB，足够容纳正常规则文档又不会拖垮内存。 */
    private val maxRuleFileBytes: Int = DEFAULT_MAX_RULE_FILE_BYTES
) {

    init {
        require(maxRuleFileBytes > 0) { "maxRuleFileBytes 必须为正数，实际为 $maxRuleFileBytes" }
    }

    companion object {
        const val DEFAULT_MAX_RULE_FILE_BYTES: Int = 256 * 1024
    }

    /** 从完整 Profile 载入工作区上下文。 */
    fun load(profile: EnvironmentProfile): WorkspaceContext =
        load(profile.workspaces, profile.mcpServers)

    /**
     * 按工作区配置与 MCP 列表载入上下文。
     *
     * @param config 工作区配置
     * @param mcpServers Profile 中的 MCP 服务器列表；内部会过滤掉 enabled=false 的项
     */
    fun load(
        config: WorkspaceConfig,
        mcpServers: List<McpServerConfig> = emptyList()
    ): WorkspaceContext {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        // ---------- 1. 校验 cwd ----------
        val cwd = validateCwd(config.cwd, errors)

        // ---------- 2. 校验 additionalDirectories ----------
        val additionalDirectories = mutableListOf<Path>()
        val seenAdditional = LinkedHashSet<Path>()
        for (raw in config.additionalDirectories) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                errors.add("additionalDirectories 中存在空白路径")
                continue
            }
            val path = parsePath(trimmed, "additionalDirectories", errors) ?: continue
            if (!path.isAbsolute) {
                errors.add("additionalDirectory 必须为绝对路径：$trimmed")
                continue
            }
            if (!Files.exists(path)) {
                errors.add("additionalDirectory 不存在：$path")
                continue
            }
            if (!Files.isDirectory(path)) {
                errors.add("additionalDirectory 不是目录：$path")
                continue
            }
            val normalized = path.normalize()
            if (seenAdditional.add(normalized)) {
                additionalDirectories.add(normalized)
            }
        }

        // ---------- 3. 校验 readOnlyPaths（非致命，仅提示）----------
        val readOnlyPaths = mutableListOf<Path>()
        for (raw in config.readOnlyPaths) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val path = runCatching { Path.of(trimmed) }.getOrNull()
            if (path == null) {
                warnings.add("只读路径非法，已忽略：$trimmed")
                continue
            }
            if (!path.isAbsolute) {
                warnings.add("只读路径必须为绝对路径，已忽略：$trimmed")
                continue
            }
            val normalized = path.normalize()
            if (!Files.exists(normalized)) {
                warnings.add("只读路径不存在：$normalized")
            }
            readOnlyPaths.add(normalized)
        }

        // ---------- 4. 收集规则文件 ----------
        val ruleFiles = mutableListOf<RuleFileEntry>()
        val cwdUsable = cwd != null && cwd.isAbsolute && Files.isDirectory(cwd)
        if (!cwdUsable) {
            if (config.ruleFiles.isNotEmpty()) {
                warnings.add("工作区 cwd 无效，已跳过规则文件收集")
            }
        } else {
            for (rawRule in config.ruleFiles) {
                val name = rawRule.trim()
                if (name.isEmpty()) {
                    warnings.add("ruleFiles 中存在空白文件名，已忽略")
                    continue
                }
                val rulePath = try {
                    val candidate = Path.of(name)
                    if (candidate.isAbsolute) candidate.normalize() else cwd.resolve(candidate).normalize()
                } catch (ex: InvalidPathException) {
                    warnings.add("规则文件路径非法，已忽略：$name（${ex.message}）")
                    continue
                }

                if (!Files.isRegularFile(rulePath)) {
                    ruleFiles.add(
                        RuleFileEntry(
                            name = name,
                            path = rulePath,
                            exists = false,
                            sizeBytes = 0L,
                            content = "",
                            truncated = false
                        )
                    )
                    warnings.add("规则文件不存在：$rulePath")
                    continue
                }

                val sizeBytes = runCatching { Files.size(rulePath) }.getOrElse { -1L }
                if (sizeBytes < 0) {
                    warnings.add("无法获取规则文件大小：$rulePath")
                }

                try {
                    val (content, truncated) = readRuleFileWithLimit(rulePath)
                    ruleFiles.add(
                        RuleFileEntry(
                            name = name,
                            path = rulePath,
                            exists = true,
                            sizeBytes = if (sizeBytes >= 0) sizeBytes else content.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                            content = content,
                            truncated = truncated
                        )
                    )
                    if (truncated) {
                        warnings.add("规则文件超过大小限制（${maxRuleFileBytes} 字节），已截断读取：$rulePath")
                    }
                } catch (ex: Exception) {
                    warnings.add("读取规则文件失败：$rulePath（${ex.message ?: ex::class.simpleName}）")
                    ruleFiles.add(
                        RuleFileEntry(
                            name = name,
                            path = rulePath,
                            exists = true,
                            sizeBytes = if (sizeBytes >= 0) sizeBytes else 0L,
                            content = "",
                            truncated = false
                        )
                    )
                }
            }
        }

        // ---------- 5. 组装启用的 MCP 服务器 ----------
        // 禁用项保留在 Profile 中但不应进入 ACP session/new，过滤在这里统一完成。
        val enabledMcpServers = mcpServers.filter { it.enabled }

        return WorkspaceContext(
            cwd = cwd,
            additionalDirectories = additionalDirectories,
            ruleFiles = ruleFiles,
            readOnlyPaths = readOnlyPaths,
            mcpServers = enabledMcpServers,
            errors = errors,
            warnings = warnings
        )
    }

    /** 校验 cwd：非空、合法路径、绝对路径、存在且为目录。 */
    private fun validateCwd(rawCwd: String, errors: MutableList<String>): Path? {
        val trimmed = rawCwd.trim()
        if (trimmed.isEmpty()) {
            errors.add("workspaces.cwd 未配置")
            return null
        }
        val path = parsePath(trimmed, "workspaces.cwd", errors) ?: return null
        if (!path.isAbsolute) {
            errors.add("workspaces.cwd 必须为绝对路径：$trimmed")
            return null
        }
        if (!Files.exists(path)) {
            errors.add("workspaces.cwd 不存在：$path")
            return null
        }
        if (!Files.isDirectory(path)) {
            errors.add("workspaces.cwd 不是目录：$path")
            return null
        }
        return path.normalize()
    }

    /** 解析路径字符串并把 InvalidPathException 转为可读错误。 */
    private fun parsePath(raw: String, fieldName: String, errors: MutableList<String>): Path? {
        return try {
            Path.of(raw)
        } catch (ex: InvalidPathException) {
            errors.add("$fieldName 路径非法：$raw（${ex.message}）")
            null
        }
    }

    /**
     * 最多读取 limit+1 字节以判断是否超限，只解码 limit 字节。
     *
     * WHY：不依赖 `Files.size` 做最终判断（文件可能在检查后被追加），直接按字节流读取上限，
     * 保证无论文件多大，内存占用都被约束在 O(limit) 内。
     */
    private fun readRuleFileWithLimit(path: Path): Pair<String, Boolean> {
        Files.newInputStream(path).use { input ->
            val buffer = input.readNBytes(maxRuleFileBytes + 1)
            val truncated = buffer.size > maxRuleFileBytes
            val contentBytes = if (truncated) buffer.copyOf(maxRuleFileBytes) else buffer
            return String(contentBytes, StandardCharsets.UTF_8) to truncated
        }
    }
}
