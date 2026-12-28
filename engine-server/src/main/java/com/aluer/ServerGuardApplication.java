package com.aluer;

import com.aluer.core.platform.ServiceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.EnableAsync;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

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
        // 统一入口：由 AluerLauncher 决定同进程启动 CLI + GUI 还是仅 CLI（--headless/无显示环境）。
        com.aluer.launcher.AluerLauncher.main(args);
    }

    /**
     * 仅以 CLI 模式启动引擎（保持原有行为）。
     */
    public static ConfigurableApplicationContext start(String[] args) {
        return start(args, null);
    }

    /**
     * 启动 Spring Boot 引擎；若提供 [onStarted]，则在 Spring 上下文已刷新、Web 容器已监听、
     * 但 Spring Shell 交互式 runner 尚未阻塞当前线程时回调（ApplicationStartedEvent）。
     *
     * WHY：Spring Shell 的 InteractiveShellRunner 在 SpringApplication.run 内部永久阻塞读取终端输入；
     * 合并 GUI 的启动器在后台线程运行引擎，必须通过 ApplicationStartedEvent 得知“引擎就绪 + 实际端口可用”，
     * 才能在主线程启动 Compose GUI；否则会在 run() 返回等待上死锁。
     */
    public static ConfigurableApplicationContext start(String[] args, Consumer<ConfigurableApplicationContext> onStarted) {
        SpringApplication application = new SpringApplication(ServerGuardApplication.class);
        AtomicBoolean initialized = new AtomicBoolean(false);
        if (onStarted != null) {
            application.addListeners((ApplicationListener<ApplicationStartedEvent>) event -> {
                ConfigurableApplicationContext startedContext = event.getApplicationContext();
                initializeRuntime(startedContext);
                if (initialized.compareAndSet(false, true)) {
                    onStarted.accept(startedContext);
                }
            });
        }
        context = application.run(args);
        if (initialized.compareAndSet(false, true)) {
            initializeRuntime(context);
            if (onStarted != null) {
                onStarted.accept(context);
            }
        }
        return context;
    }

    private static final AtomicBoolean RUNTIME_INITIALIZED = new AtomicBoolean(false);

    private static void initializeRuntime(ConfigurableApplicationContext ctx) {
        context = ctx;
        // 注册 Bean 查找器，供不依赖 Spring 的模块（如插件系统）按类型获取引擎服务。
        // Lookup 为泛型方法接口，无法用 lambda 实现，使用匿名类委托给 Spring 容器。
        ServiceRegistry.setLookup(new ServiceRegistry.Lookup() {
            @Override
            public <T> T getBean(Class<T> type) {
                return ctx.getBean(type);
            }
        });
        if (RUNTIME_INITIALIZED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                logger.info("JVM shutdown hook triggered — closing application context");
                if (context != null) {
                    context.close();
                }
            }, "serverguard-shutdown-hook"));
        }
        logger.info("Aluer ServerGuard v5.2.0 is ready");
        String port = "8080";
        if (ctx instanceof org.springframework.boot.web.context.WebServerApplicationContext webContext) {
            port = String.valueOf(webContext.getWebServer().getPort());
        } else {
            port = ctx.getEnvironment().getProperty("server.port", "8080");
        }
        logger.info("Agent WebSocket endpoint: ws://0.0.0.0:{}/agent/v2", port);
    }

    public static ConfigurableApplicationContext getContext() {
        return context;
    }
}
