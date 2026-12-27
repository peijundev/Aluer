package com.aluer.config;

import com.aluer.server.LegacyAgentWebSocketHandler;
import com.aluer.server.MinecraftAgentGateway;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 配置 — 注册 Agent 通信端点。
 *
 * <p>协议 v2 Agent（重写后的 serverguard-agent.jar）通过 {@code ws://host:port/agent/v2?agentId=xxx}
 * 连接；旧版 {@code /agent} 端点保留路径但仅用于返回明确的升级提示并关闭连接，不做协议兼容。</p>
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final MinecraftAgentGateway minecraftAgentGateway;

    public WebSocketConfig(MinecraftAgentGateway minecraftAgentGateway) {
        this.minecraftAgentGateway = minecraftAgentGateway;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(minecraftAgentGateway, "/agent/v2")
            .setAllowedOrigins("*");
        registry.addHandler(new LegacyAgentWebSocketHandler(), "/agent")
            .setAllowedOrigins("*");
    }
}
