package com.aluer;

import com.aluer.core.platform.ServiceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Aluer ServerGuard 主应用入口（外部引擎）
 *
 * 独立运行，等待 Paper 插件 Agent 通过 WebSocket 连接并推送实时数据。
 * 同时保留传统 external 监控模式的进程保活和日志分析能力。
 */
@SpringBootApplication
@EnableAsync
public class ServerGuardApplication {
    private static final Logger logger = LoggerFactory.getLogger(ServerGuardApplication.class);
    private static volatile ConfigurableApplicationContext context;

    public static void main(String[] args) {
        context = SpringApplication.run(ServerGuardApplication.class, args);
        // 注册 Bean 查找器，供不依赖 Spring 的模块（如插件系统）按类型获取引擎服务。
        // Lookup 为泛型方法接口，无法用 lambda 实现，使用匿名类委托给 Spring 容器。
        ServiceRegistry.setLookup(new ServiceRegistry.Lookup() {
            @Override
            public <T> T getBean(Class<T> type) {
                return context.getBean(type);
            }
        });

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.info("JVM shutdown hook triggered — closing application context");
            if (context != null) {
                context.close();
            }
        }, "serverguard-shutdown-hook"));

        logger.info("Aluer ServerGuard v5.2.0 is ready");
        logger.info("Agent WebSocket endpoint: ws://0.0.0.0:{}/agent/v2", context.getEnvironment().getProperty("server.port", "8080"));
    }

    public static ConfigurableApplicationContext getContext() {
        return context;
    }
}
