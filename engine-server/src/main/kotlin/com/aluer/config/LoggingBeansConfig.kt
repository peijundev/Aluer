package com.aluer.config

import com.aluer.server.logs.EngineLogHub
import com.aluer.server.logs.LogHub
import com.aluer.server.logs.LogSecretRedactor
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 日志基础设施的 Spring 装配。
 *
 * <p>Logback Appender 在 Spring 容器启动前就需要通过 [EngineLogHub] / [LogSecretRedactor]
 * 静态单例接入；这里把同一实例注册为 Spring Bean，业务 Bean 通过构造器注入使用，
 * 避免在业务代码中直接引用全局静态对象。</p>
 */
@Configuration(proxyBeanMethods = false)
class LoggingBeansConfig {

    @Bean
    fun logHub(): LogHub = EngineLogHub.hub

    @Bean
    fun logSecretRedactor(): LogSecretRedactor = LogSecretRedactor
}
