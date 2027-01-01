package com.aluer.service;

import com.aluer.ai.*;
import com.aluer.hooks.HookAnalysis;
import com.aluer.hooks.HookPoint;
import com.aluer.alert.EmailAlertService;
import com.aluer.config.ServerGuardConfig;
import com.aluer.model.AlertEvent;
import com.aluer.model.AlertType;
import com.aluer.model.MetricsData;
import com.aluer.monitor.ProcessMonitor;
import com.aluer.monitor.ResourceMonitor;
import com.aluer.server.MinecraftAgentGateway;
import com.aluer.server.hooks.HookService;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ServerGuard 核心调度服务
 *
 * 负责：
 * 1. 外部监控模式：进程保活 + 资源监控 + 日志分析（传统 external mode）
 * 2. Agent 模式：接收 Paper 插件 Agent 通过 WebSocket 推送的实时事件/指标/告警
 * 3. 告警处理管道（AI 分析 + 自动执行 + 邮件通知），两种模式共用
 */
@Service
@Order(Ordered.HIGHEST_PRECEDENCE + 500)
public class ServerGuardService implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(ServerGuardService.class);

    private final ServerGuardConfig config;
    private final ProcessMonitor processMonitor;
    private final ResourceMonitor resourceMonitor;
    private final AdaptiveThreshold adaptiveThreshold;
    private final AnomalyDetector anomalyDetector;
    private final TimeSeriesPredictor timeSeriesPredictor;
    private final AttackDetector attackDetector;
    private final EmailAlertService emailAlertService;
    private final HookService hookService;
    private final AutoExecutor autoExecutor;

    /** 最近一次采集的服务器指标，供健康报告 Hook 构建上下文。 */
    private volatile MetricsData latestMetrics;

    private final ObjectProvider<MinecraftAgentGateway> agentServerProvider;
    private final ObjectProvider<AgentCommandDispatcher> agentCommandDispatcherProvider;
    /** 多实例自托管管理器；用于在自托管服务端尚未启动时跳过外部资源监控。 */
    private final ObjectProvider<com.aluer.selfhost.ServerInstanceManager> instanceManagerProvider;
    private final int serverPort;

    /** Agent WebSocket 服务器（接收 Paper 插件 Agent 的实时数据推送） */
    private MinecraftAgentGateway agentServer;

    /** Agent 命令调度器（通过 WebSocket 向 Agent 下发防御指令） */
    private AgentCommandDispatcher agentCommandDispatcher;

    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean running = new AtomicBoolean(true);

    /** Agent 推送的事件/告警计数 */
    private final AtomicBoolean agentHandlersRegistered = new AtomicBoolean(false);

    public ServerGuardService(
            ServerGuardConfig config,
            ProcessMonitor processMonitor,
            ResourceMonitor resourceMonitor,
            AdaptiveThreshold adaptiveThreshold,
            AnomalyDetector anomalyDetector,
            TimeSeriesPredictor timeSeriesPredictor,
            AttackDetector attackDetector,
            EmailAlertService emailAlertService,
            HookService hookService,
            AutoExecutor autoExecutor,
            ObjectProvider<MinecraftAgentGateway> agentServerProvider,
            ObjectProvider<AgentCommandDispatcher> agentCommandDispatcherProvider,
            ObjectProvider<com.aluer.selfhost.ServerInstanceManager> instanceManagerProvider,
            @Value("${server.port:8080}") int serverPort) {
        this.agentServerProvider = agentServerProvider;
        this.agentCommandDispatcherProvider = agentCommandDispatcherProvider;
        this.instanceManagerProvider = instanceManagerProvider;
        this.serverPort = serverPort;
        this.config = config;
        this.processMonitor = processMonitor;
        this.resourceMonitor = resourceMonitor;
        this.adaptiveThreshold = adaptiveThreshold;
        this.anomalyDetector = anomalyDetector;
        this.timeSeriesPredictor = timeSeriesPredictor;
        this.attackDetector = attackDetector;
        this.emailAlertService = emailAlertService;
        this.hookService = hookService;
        this.autoExecutor = autoExecutor;

        this.scheduler = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "serverguard-scheduler");
            t.setDaemon(false);
            return t;
        });
    }

    @Override
    public void run(ApplicationArguments args) {
        agentServer = agentServerProvider.getIfAvailable();
        agentCommandDispatcher = agentCommandDispatcherProvider.getIfAvailable();
        printBanner();
        validateConfiguration();

        // 注册 Agent WebSocket 事件处理器
        if (agentServer != null) {
            registerAgentHandlers();
            agentHandlersRegistered.set(true);
            logger.info("Agent WebSocket handlers registered — ready to receive agent data");
        }

        // 启动监控（external 模式使用传统监控，agent 模式使用 agent 推送 + 传统指标补充）
        startMonitoring();
    }

    /**
     * 由 Spring 容器关闭时调用，优雅停止调度器与告警服务。
     *
     * <p>WHY：启动逻辑运行在 {@code @Order} 早于 Spring Shell 的 {@code ApplicationRunner} 中；
     * 关闭同样交由 Spring 生命周期管理，不再自行注册 JVM ShutdownHook。</p>
     */
    @PreDestroy
    public void shutdown() {
        logger.info("Shutdown signal received, gracefully stopping...");
        running.set(false);
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(8, TimeUnit.SECONDS)) scheduler.shutdownNow();
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
        emailAlertService.shutdown();
        logger.info("Aluer ServerUtility stopped");
    }

    // ─── Agent 事件处理器注册 ──────────────────────────

    private void registerAgentHandlers() {
        // 事件处理器：将 Agent 推送的原始事件转换为指标数据
        agentServer.setEventHandler((agentId, data) -> {
            try {
                String eventType = data.get("eventType") != null ? data.get("eventType").getAsString() : "";
                JsonObject eventData = data.getAsJsonObject("data");

                // 将事件数据注入 AI 分析引擎的指标流
                MetricsData metrics = buildMetricsFromAgentEvent(eventType, eventData);
                if (metrics != null) {
                    adaptiveThreshold.addMetric(metrics);
                    anomalyDetector.addMetric(metrics);
                }
            } catch (Exception e) {
                logger.debug("Failed to process agent event: {}", e.getMessage());
            }
        });

        // 指标处理器：Agent 定期推送的 TPS/包速率等指标
        agentServer.setMetricsHandler((agentId, data) -> {
            try {
                MetricsData metrics = new MetricsData();
                metrics.setTps(data.get("tps") != null ? data.get("tps").getAsDouble() : 20.0);
                metrics.setOnlinePlayers(data.get("onlinePlayers") != null ? data.get("onlinePlayers").getAsInt() : 0);
                metrics.setConnections(metrics.getOnlinePlayers());

                adaptiveThreshold.addMetric(metrics);
                anomalyDetector.addMetric(metrics);
                timeSeriesPredictor.addMetric(metrics);
            } catch (Exception e) {
                logger.debug("Failed to process agent metrics: {}", e.getMessage());
            }
        });

        // 告警处理器：Agent 即时检测到的安全告警
        agentServer.setAlertHandler((agentId, data) -> {
            try {
                AlertEvent alert = new AlertEvent();
                String alertType = data.get("alertType") != null ? data.get("alertType").getAsString() : "SECURITY_OTHER";

                // 映射告警类型字符串到 AlertType 枚举
                try {
                    alert.setType(AlertType.valueOf(alertType));
                } catch (IllegalArgumentException e) {
                    alert.setType(AlertType.SECURITY_OTHER);
                }

                alert.setMessage(data.get("message") != null ? data.get("message").getAsString() : "");
                alert.setConfidence(data.get("confidence") != null ? data.get("confidence").getAsDouble() : 0.5);
                alert.setSource(data.get("source") != null ? data.get("source").getAsString() : agentId);
                alert.setTimestamp(Instant.now().toEpochMilli());

                handleAlert(alert);
            } catch (Exception e) {
                logger.debug("Failed to process agent alert: {}", e.getMessage());
            }
        });
    }

    /** 从 Agent 事件构建 MetricsData 快照 */
    private MetricsData buildMetricsFromAgentEvent(String eventType, JsonObject data) {
        // 跟踪玩家在线数变化
        if ("PLAYER_JOIN".equals(eventType) || "PLAYER_QUIT".equals(eventType)) {
            MetricsData m = new MetricsData();
            m.setTps(20.0); // 由定期 metrics 推送更新精确值
            m.setConnections(1); // 连接变化
            return m;
        }
        return null;
    }

    // ─── Banner ────────────────────────────────────────

    private void printBanner() {
        // Banner 已由 src/main/resources/banner.txt 提供（Spring Boot 启动时自动渲染）
        // 此处仅输出补充信息
        boolean hasAgent = agentServer != null;
        logger.info("Aluer API:  http://0.0.0.0:{}/api", serverPort);
        if (hasAgent) {
            logger.info("Agent WS:   ws://0.0.0.0:{}/agent/v2", serverPort);
        }
        logger.info("Type 'help' in the shell for full command reference.");
        logger.info("");
    }

    private void validateConfiguration() {
        int warnings = 0;
        if (!hookService.hasEnabledHook(HookPoint.ALERT_ANALYZE)) {
            logger.info("CONFIG: 未配置 alert.analyze Hook，AI 告警分析关闭（确定性规则路径保持生效）");
        }
        if (warnings > 0) {
            logger.info("Configuration check complete: {} warning(s) found.", warnings);
        } else {
            logger.info("Configuration validated successfully.");
        }
    }

    // ─── 监控循环 ──────────────────────────────────────

    private void startMonitoring() {
        int interval = config.getMinecraft().getCheckIntervalSeconds();

        // 进程保活（external 模式使用）
        if (!config.isPluginMode()) {
            scheduler.scheduleAtFixedRate(this::checkProcess, 0, interval, TimeUnit.SECONDS);
        }

        scheduler.scheduleAtFixedRate(this::collectAndAnalyzeMetrics, 5, interval, TimeUnit.SECONDS);

        if (config.getAi().getHooks().isEnabled() && config.getAi().getHooks().isAutoAnalyzeAlerts()
                && hookService.hasEnabledHook(HookPoint.HEALTH_REPORT)) {
            int aiInterval = config.getAi().getHooks().getAnalysisIntervalSeconds();
            scheduler.scheduleAtFixedRate(this::runHookHealthAnalysis, aiInterval, aiInterval, TimeUnit.SECONDS);
        }

        logger.info("Monitoring started with {}s interval", interval);
    }

    private void checkProcess() {
        // 自托管模式使用 SelfHostedSetupService/SelfHostedBootstrap 管理受管 Paper 生命周期，
        // 不再调用 systemctl 保活，避免在服务端首次初始化/停止期间误触发外部重启。
        if (config.getSelfhost().isEnabled()) {
            return;
        }
        try {
            AlertEvent event = processMonitor.checkAndRestart();
            if (event != null) handleAlert(event);
        } catch (Exception e) {
            logger.error("Process check failed: {}", e.getMessage());
        }
    }

    /**
     * 自托管模式下，在托管服务端启动之前不进行外部资源监控，避免产生
     * “No Java process found” 与 TPS 0.0 的误报告警；任意托管实例运行后恢复采集。
     */
    private boolean selfHostedServerNotStarted() {
        if (!config.getSelfhost().isEnabled()) {
            return false;
        }
        com.aluer.selfhost.ServerInstanceManager manager = instanceManagerProvider != null
                ? instanceManagerProvider.getIfAvailable() : null;
        return manager != null && !manager.hasRunningInstance();
    }

    private void collectAndAnalyzeMetrics() {
        try {
            if (selfHostedServerNotStarted()) {
                return;
            }
            MetricsData data = resourceMonitor.collectMetrics();
            if (!resourceMonitor.isProcessAvailable()) {
                return;
            }
            latestMetrics = data;
            adaptiveThreshold.addMetric(data);
            anomalyDetector.addMetric(data);
            timeSeriesPredictor.addMetric(data);

            List<AlertEvent> resourceAlerts = resourceMonitor.checkThresholds(data);
            for (AlertEvent alert : resourceAlerts) handleAlert(alert);

            if (config.getAi().isEnabled() && config.getAi().isUseIsolationForest()) {
                AlertEvent aiAlert = anomalyDetector.detectAnomaly(data);
                if (aiAlert != null) handleAlert(aiAlert);
            }

            if (config.getAi().isEnabled() && config.getAi().isUsePrediction()) {
                TimeSeriesPredictor.PredictionResult prediction = timeSeriesPredictor.predict();
                if (prediction != null && prediction.isWillBreachThreshold() && prediction.getConfidence() > 0.6) {
                    logger.warn("TPS Prediction: {} (confidence: {}%) — {}",
                        prediction.getPredictedValue(), Math.round(prediction.getConfidence() * 100), prediction.getRecommendation());
                }
            }

            List<AlertEvent> attackAlerts = attackDetector.analyzeThreats();
            for (AlertEvent alert : attackAlerts) handleAlert(alert);

        } catch (Exception e) {
            logger.error("Metrics collection failed: {}", e.getMessage());
        }
    }

    /**
     * 周期性触发健康报告 Hook。
     *
     * <p>WHY：原内置模型定时健康分析已迁移为 ACP health.report Hook；未配置 Hook 或未绑定
     * Agent 时直接返回，不阻塞调度线程。HookService 内部按策略超时等待 ACP Agent 返回。</p>
     */
    private void runHookHealthAnalysis() {
        if (selfHostedServerNotStarted()) return;
        if (!hookService.hasEnabledHook(HookPoint.HEALTH_REPORT)) return;
        try {
            MetricsData data = latestMetrics != null ? latestMetrics : resourceMonitor.collectMetrics();
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("tps", data.getTps());
            context.put("cpuUsage", data.getCpuUsage());
            context.put("memoryUsage", data.getMemoryUsage());
            context.put("onlinePlayers", data.getOnlinePlayers());
            context.put("connections", data.getConnections());
            HookAnalysis healthReport = hookService.healthReport(context);
            if (healthReport == null) return;
            logger.info("=== ACP Hook Health Report ===");
            logger.info("Status: {}", healthReport.getSeverity());
            logger.info("Summary: {}", healthReport.getDescription());
            if ("critical".equals(healthReport.getSeverity()) || "warning".equals(healthReport.getSeverity())) {
                for (String action : healthReport.getRecommendedActions()) {
                    logger.warn("Recommendation: {}", action);
                }
            }
        } catch (Exception e) {
            logger.error("ACP Hook health analysis failed: {}", e.getMessage());
        }
    }

    // ─── 告警处理管道 ──────────────────────────────────

    private void handleAlert(AlertEvent alert) {
        logger.warn("Alert [{}]: {} (confidence: {}%)", alert.getType(), alert.getMessage(), Math.round(alert.getConfidence() * 100));

        // 告警深度分析经 ACP alert.analyze Hook 异步执行；未配置 Hook 时保持确定性告警路径
        if (config.getAi().getHooks().isEnabled() && config.getAi().getHooks().isAutoAnalyzeAlerts()
                && hookService.hasEnabledHook(HookPoint.ALERT_ANALYZE)) {
            hookService.analyzeAlert(alert).thenAccept(hookAnalysis -> {
                if (hookAnalysis == null) {
                    return;
                }
                AiAnalysisResult analysis = toAiAnalysisResult(hookAnalysis);
                logger.info("  [ACP Hook Analysis] severity={}, rootCause={}", analysis.getSeverity(), analysis.getRootCause());
                alert.setRootCause(analysis.getRootCause());
                alert.setSuggestedAction(String.join("; ", analysis.getRecommendedActions()));

                if (!config.getAi().getHooks().getAutoExecute().isEnabled()) {
                    return;
                }
                // Agent 模式下通过协议 v2 WebSocket 下发命令，external 模式下通过 RCON
                if (agentCommandDispatcher != null && agentServer != null && agentServer.getConnectedAgentCount() > 0) {
                    agentCommandDispatcher.dispatchAutoAction(analysis, alert, agentServer);
                } else {
                    autoExecutor.executeAutoAction(analysis, alert);
                }
            });
        }

        emailAlertService.sendAlert(alert);
    }

    /** 将 Hook 结构化分析结果转换为引擎自动执行器使用的模型对象。 */
    private AiAnalysisResult toAiAnalysisResult(HookAnalysis hookAnalysis) {
        AiAnalysisResult result = new AiAnalysisResult();
        result.setSeverity(hookAnalysis.getSeverity());
        result.setRootCause(hookAnalysis.getRootCause());
        result.setDescription(hookAnalysis.getDescription());
        result.setAutoAction(hookAnalysis.getAutoAction());
        result.setConfidence(hookAnalysis.getConfidence());
        for (String action : hookAnalysis.getRecommendedActions()) {
            result.addRecommendedAction(action);
        }
        return result;
    }

    public boolean isRunning() { return running.get(); }
    public void stop() { running.set(false); }

    /**
     * 对外统一告警发布入口。
     *
     * <p>供插件系统等外部模块复用统一的告警处理管道（AI 分析、邮件通知、自动处置），
     * 避免各模块各自实现一套告警逻辑。</p>
     */
    public void publishAlert(AlertEvent alert) {
        handleAlert(alert);
    }
}
