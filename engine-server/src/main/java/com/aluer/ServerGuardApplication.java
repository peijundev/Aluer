package com.aluer;

import com.aluer.config.AluerProperties;
import com.aluer.launcher.AluerProfiles;
import com.aluer.server.data.AluerDataBootstrap;
import com.aluer.launcher.AluerStartupProfiles;
import com.aluer.launcher.ResolvedStartup;
import com.aluer.launcher.ServiceModeBootstrap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.EnableAsync;

import java.util.Arrays;

/**
 * Aluer ServerUtility 主应用入口。
 *
 * <p>标准 Spring Boot 启动：由 [AluerStartupProfiles] 将旧的 UI 开关或运行环境映射为
 * Spring Profile（desktop / cli / server），随后交给 {@link SpringApplication} 创建并管理
 * 整个应用上下文。GUI、监控调度、自托管启动恢复与 Spring Shell 命令均为容器中的 Bean，
 * 通过 {@code @Order} 的 {@code ApplicationRunner} 与 Spring Shell 的交互式 Runner 协作。</p>
 */
@SpringBootApplication
@EnableAsync
@EnableConfigurationProperties(AluerProperties.class)
public class ServerGuardApplication {
    private static final Logger logger = LoggerFactory.getLogger(ServerGuardApplication.class);

    public static void main(String[] args) {
        // 在 Spring Boot / Logback 初始化前确定统一数据目录并迁移旧 ~/.aluer 数据
        AluerDataBootstrap.prepare();
        ResolvedStartup startup = AluerStartupProfiles.resolve(args);
        String[] springArgs = startup.getArgs().toArray(new String[0]);
        boolean serverProfile = startup.getServiceMode()
            || AluerStartupProfiles.requestsServerProfile(springArgs, System.getenv(), System.getProperty("spring.profiles.active"));
        if (startup.getServiceMode()) {
            // SVC=1 强制服务模式：固定 server Profile，避免外部显式 Profile 意外启动 GUI/CLI。
            System.setProperty("spring.profiles.active", AluerProfiles.SERVER);
            ServiceModeBootstrap.prepare(springArgs);
        } else if (serverProfile) {
            // 显式 --spring.profiles.active=server 同样需要 API 令牌保护（默认监听 0.0.0.0）
            ServiceModeBootstrap.prepareForServer(springArgs);
        }
        SpringApplication application = new SpringApplication(ServerGuardApplication.class);
        if (!startup.getProfiles().isEmpty()) {
            logger.info("Aluer 启动 Profile: {}", String.join(",", startup.getProfiles()));
            application.setAdditionalProfiles(startup.getProfiles().toArray(String[]::new));
        }
        ConfigurableApplicationContext context = application.run(startup.getArgs().toArray(String[]::new));
        // cli Profile 下 SpringApplication.run 会阻塞在交互式 Spring Shell，Shell 退出后返回；
        // 此时关闭 Spring 上下文以退出 Web 容器与进程（server Profile 下 run 立即返回，不能关闭）。
        String[] activeProfiles = context.getEnvironment().getActiveProfiles();
        boolean cliOnly = Arrays.asList(activeProfiles).contains(AluerProfiles.CLI)
            && !Arrays.asList(activeProfiles).contains(AluerProfiles.DESKTOP);
        if (cliOnly) {
            // 遗留模块可能存在非守护线程，使用 SpringApplication.exit 关闭上下文后显式退出进程
            System.exit(SpringApplication.exit(context));
        }
    }
}
