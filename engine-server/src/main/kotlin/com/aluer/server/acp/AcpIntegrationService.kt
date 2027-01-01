package com.aluer.server.acp

import com.aluer.paths.AluerPaths
import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.AcpPermissionMode
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.WorkspaceConfig
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.nio.file.Path

/**
 * 系统 Claude Code / Codex 一键连接服务。
 *
 * <p>负责检测本机 CLI/ACP 适配器，并在用户点击“一键连接”时创建/更新专用 Environment Profile、
 * 配置 Agent 启动命令（直接适配器或 npx 自动拉取）、启动 Agent 并完成握手。</p>
 */
@Service
class AcpIntegrationService(
    private val acpEngineService: AcpEngineService,
    private val detector: SystemAgentDetector = SystemAgentDetector(),
    private val dataDirProvider: () -> Path = { AluerPaths.dataDirPath() },
) {
    private val logger = LoggerFactory.getLogger(AcpIntegrationService::class.java)

    /** 列出可一键连接的系统 Agent 及其检测状态。 */
    fun listIntegrations(): List<Map<String, Any?>> = detector.listAll().map { it.toMap() }

    /**
     * 一键连接并启动系统 ACP Agent。
     *
     * <p>幂等：重复调用会更新对应 Profile/Agent 配置并重启 Agent。默认写入
     * `system-agents` Profile，保留已有其他 Agent 定义。</p>
     */
    fun quickConnect(
        kind: String,
        permissionMode: String? = null,
        workspaceDir: String? = null,
        profileId: String? = null,
        agentId: String? = null,
    ): Map<String, Any?> {
        logger.info("开始检测系统 ACP Agent: kind={}", kind)
        val integration = detector.detect(kind)
        if (!integration.ready) {
            logger.warn("系统 ACP Agent 不可用: kind={}, hint={}", kind, integration.hint)
            throw IllegalArgumentException(integration.hint)
        }
        logger.info(
            "系统 ACP Agent 已就绪: kind={}, displayName={}, launchMode={}",
            integration.kind, integration.displayName, integration.launchMode,
        )
        val normalizedKind = integration.kind
        val targetProfileId = profileId?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_PROFILE_ID
        val targetAgentId = agentId?.trim()?.takeIf { it.isNotEmpty() } ?: when (normalizedKind) {
            "CLAUDE_CODE" -> "claude-code"
            "CODEX" -> "codex"
            else -> normalizedKind.lowercase()
        }
        val requestedMode = permissionMode?.trim()?.takeIf { it.isNotEmpty() }
        val mode = requestedMode?.let {
            runCatching { AcpPermissionMode.valueOf(it.uppercase()) }.getOrNull()
                ?: throw IllegalArgumentException("无效的权限模式: $it（支持 READ_ONLY / WORKSPACE_WRITE / FULL_ACCESS）")
        } ?: AcpPermissionMode.READ_ONLY

        val existing = acpEngineService.loadProfile(targetProfileId)
        val workspace = workspaceDir?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.workspaces?.cwd?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.dir")?.takeIf { it.isNotBlank() }
            ?: "."

        val npmCacheDir = dataDirProvider().resolve("npm-cache").toAbsolutePath().normalize().toString()
        val envVars = linkedMapOf(
            "npm_config_cache" to npmCacheDir,
            "npm_config_update_notifier" to "false",
        )
        val preset = when (normalizedKind) {
            "CLAUDE_CODE" -> AcpAdapterPreset.CLAUDE_CODE
            "CODEX" -> AcpAdapterPreset.CODEX
            else -> AcpAdapterPreset.CUSTOM
        }
        val agentConfig = AcpAgentConfig(
            id = targetAgentId,
            name = integration.displayName,
            adapterPreset = preset,
            command = integration.command,
            args = integration.args,
            cwd = workspace,
            envVars = envVars,
            autoStart = true,
            permissionMode = mode,
        )
        val baseProfile = existing ?: EnvironmentProfile(
            id = targetProfileId,
            name = DEFAULT_PROFILE_NAME,
            description = "一键连接的本机 ACP Agent（Claude Code / Codex）",
            workspaces = WorkspaceConfig(cwd = workspace),
        )
        val updatedProfile = baseProfile.copy(
            workspaces = if (baseProfile.workspaces.cwd.isBlank()) {
                baseProfile.workspaces.copy(cwd = workspace)
            } else {
                baseProfile.workspaces
            },
            acpAgents = baseProfile.acpAgents.filterNot { it.id == targetAgentId } + agentConfig,
        )
        acpEngineService.saveProfile(updatedProfile)
        logger.info(
            "已写入 ACP 环境 Profile: profile={}, agent={}, permissionMode={}, workspace={}",
            targetProfileId, targetAgentId, mode, workspace,
        )
        runCatching { acpEngineService.stopAgent(targetAgentId) }
        logger.info(
            "正在启动 ACP Agent 并等待握手: kind={}, profile={}, agent={}, launchMode={}, command={}",
            normalizedKind, targetProfileId, targetAgentId, integration.launchMode, integration.command,
        )
        val status = acpEngineService.startAgent(targetProfileId, targetAgentId)
        logger.info(
            "ACP Agent 启动并握手完成: kind={}, profile={}, agent={}, running={}",
            normalizedKind, targetProfileId, targetAgentId, status["running"],
        )
        return linkedMapOf(
            "status" to "connected",
            "profileId" to targetProfileId,
            "agentId" to targetAgentId,
            "kind" to normalizedKind,
            "displayName" to integration.displayName,
            "launchMode" to integration.launchMode,
            "command" to integration.command,
            "args" to integration.args,
            "agent" to status,
        )
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "system-agents"
        const val DEFAULT_PROFILE_NAME = "系统 Agent"
    }
}
