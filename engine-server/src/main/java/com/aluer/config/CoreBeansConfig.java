package com.aluer.config;

import com.aluer.server.logs.LogSecretRedactor;
import com.aluer.service.RconClient;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * core 模块基础 Bean 的 Spring 装配。
 *
 * <p>WHY：core 模块刻意不依赖 Spring，{@link ServerGuardConfig} 与 {@link RconClient}
 * 不再携带 {@code @Configuration/@Component/@ConfigurationProperties} 注解；本配置类负责在引擎侧
 * 以原有前缀（{@code serverguard}）绑定配置并注册同类型 Bean，保证自动注入行为与迁移前一致。</p>
 */
@Configuration
public class CoreBeansConfig {

    /**
     * 注册并绑定 ServerGuardConfig。
     *
     * <p>方法名保持与迁移前默认 Bean 名一致；配置绑定前缀保持 {@code serverguard}，
     * 嵌套属性映射与原有 getter/setter 完全兼容。</p>
     */
    @Bean
    @ConfigurationProperties(prefix = "serverguard")
    public ServerGuardConfig serverGuardConfig() {
        return new ServerGuardConfig();
    }

    /** 注册 RconClient，依赖已绑定的 ServerGuardConfig。 */
    @Bean
    public RconClient rconClient(ServerGuardConfig config) {
        return new RconClient(config);
    }

    /**
     * 启动时把已配置的敏感值登记到日志脱敏器，避免日志/SSE 泄露令牌与 RCON 密码。
     */
    @Bean
    public Object logSecretBootstrap(ServerGuardConfig config) {
        LogSecretRedactor.INSTANCE.registerSecret(config.getDashboard().getApiToken());
        LogSecretRedactor.INSTANCE.registerSecret(config.getMinecraft().getAgentToken());
        LogSecretRedactor.INSTANCE.registerSecret(config.getMinecraft().getRcon().getPassword());
        return new Object();
    }
}
