package com.aluer.server

import com.aluer.protocol.agent.AgentErrorCodes
import com.aluer.protocol.agent.AgentProtocolJson
import org.slf4j.LoggerFactory
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler

/**
 * 旧版 `/agent` 端点拒绝处理器。
 *
 * <p>WHY：M2 阶段已全面切换至协议 v2（`/agent/v2`），不保留旧 1.x 协议兼容。
 * 旧版插件连接到 `/agent` 时必须收到明确、可读的升级提示，而不是被静默断开后无限重连。</p>
 */
class LegacyAgentWebSocketHandler : TextWebSocketHandler() {

    private val logger = LoggerFactory.getLogger(LegacyAgentWebSocketHandler::class.java)

    private val upgradeHint =
        "Legacy /agent protocol v1 is no longer supported; upgrade serverguard-agent.jar and connect to /agent/v2"

    public override fun afterConnectionEstablished(session: WebSocketSession) {
        reject(session)
    }

    public override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        reject(session)
    }

    private fun reject(session: WebSocketSession) {
        logger.info("Rejected legacy agent connection from {}", session.remoteAddress)
        try {
            val error = AgentProtocolJson.encode(
                AgentProtocolJson.error("legacy-agent", AgentErrorCodes.LEGACY_PROTOCOL, upgradeHint)
            )
            synchronized(session) {
                if (session.isOpen) {
                    session.sendMessage(TextMessage(error))
                }
            }
        } catch (e: Exception) {
            logger.debug("Failed to send legacy protocol rejection to {}: {}", session.remoteAddress, e.message)
        } finally {
            try {
                if (session.isOpen) {
                    session.close(CloseStatus.POLICY_VIOLATION.withReason("protocol v1 unsupported"))
                }
            } catch (ignored: Exception) {
                // 连接已关闭时无需处理
            }
        }
    }
}
