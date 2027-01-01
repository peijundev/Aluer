package com.aluer.web;

import com.aluer.config.ServerGuardConfig;
import com.aluer.service.RconClient;
import com.aluer.server.hooks.HookService;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class HealthService {

    private final ServerGuardConfig config;
    private final HookService hookService;
    private final RconClient rconClient;
    private final OperatingSystemMXBean osBean;
    private final MemoryMXBean memoryBean;

    public HealthService(ServerGuardConfig config,
                         RconClient rconClient,
                         HookService hookService) {
        this.config = config;
        this.hookService = hookService;
        this.rconClient = rconClient;
        this.osBean = ManagementFactory.getOperatingSystemMXBean();
        this.memoryBean = ManagementFactory.getMemoryMXBean();
    }

    public Map<String, Object> getHealthReport() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("status", computeOverallStatus());
        report.put("timestamp", System.currentTimeMillis());
        report.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);

        report.put("components", buildComponentStatus());
        report.put("system", buildSystemInfo());
        report.put("version", resolveVersion());

        return report;
    }

    /**
     * AI/ACP Hooks 运行状态：按 Hook 配置与实际启用定义计算，不再恒返回 enabled=true。
     */
    public Map<String, Object> getAiStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        Map<String, Object> hookSummary = hookService.statusSummary();
        boolean hooksEnabled = config.getAi().getHooks().isEnabled();
        int enabledCount = asInt(hookSummary.get("enabledCount"));
        status.put("enabled", hooksEnabled && enabledCount > 0);
        status.put("mode", "ACP Hooks");
        status.put("hooksEnabled", hooksEnabled);
        status.put("definitionCount", hookSummary.get("definitionCount"));
        status.put("enabledDefinitions", enabledCount);
        status.put("runningAcpAgents", hookSummary.get("runningAcpAgents"));
        status.put("configuredPoints", hookSummary.get("configuredPoints"));
        return status;
    }

    /** 优先取打包清单中的 Implementation-Version（bootJar 由 Gradle 写入），缺失时返回 unknown。 */
    private static String resolveVersion() {
        Package pkg = HealthService.class.getPackage();
        String implementationVersion = pkg == null ? null : pkg.getImplementationVersion();
        return implementationVersion == null || implementationVersion.isBlank()
                ? "unknown"
                : implementationVersion.trim();
    }

    private static int asInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    public Map<String, Object> getLiveness() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UP");
        result.put("timestamp", System.currentTimeMillis());
        return result;
    }

    public Map<String, Object> getReadiness() {
        Map<String, Object> result = new LinkedHashMap<>();
        boolean rconOk = rconClient.isConnected() || config.getMinecraft().getRcon().isEnabled();
        result.put("status", rconOk ? "READY" : "NOT_READY");
        result.put("rcon", rconOk ? "configured" : "unavailable");
        result.put("timestamp", System.currentTimeMillis());
        return result;
    }

    private String computeOverallStatus() {
        if (!rconClient.isConnected() && config.getMinecraft().getRcon().isEnabled()) {
            return "DEGRADED";
        }
        return "HEALTHY";
    }

    private Map<String, Object> buildComponentStatus() {
        Map<String, Object> components = new LinkedHashMap<>();

        Map<String, Object> rcon = new LinkedHashMap<>();
        rcon.put("status", rconClient.isConnected() ? "UP" : "DOWN");
        rcon.put("host", config.getMinecraft().getRcon().getHost() + ":" + config.getMinecraft().getRcon().getPort());
        components.put("rcon", rcon);

        Map<String, Object> ai = new LinkedHashMap<>();
        Map<String, Object> hookSummary = hookService.statusSummary();
        ai.put("status", config.getAi().getHooks().isEnabled() ? "UP" : "DISABLED");
        ai.put("mode", "ACP Hooks");
        ai.put("definitions", hookSummary.get("definitionCount"));
        ai.put("enabledDefinitions", hookSummary.get("enabledCount"));
        ai.put("runningAcpAgents", hookSummary.get("runningAcpAgents"));
        components.put("ai-hooks", ai);

        Map<String, Object> email = new LinkedHashMap<>();
        boolean emailConfigured = !config.getAlert().getEmail().getUsername().isEmpty();
        email.put("status", emailConfigured ? "UP" : "DISABLED");
        components.put("email-alert", email);

        Map<String, Object> security = new LinkedHashMap<>();
        security.put("status", config.getSecurity().isEnabled() ? "UP" : "DISABLED");
        security.put("kernelEnabled", config.getSecurity().getKernel().isEnabled());
        security.put("autonomyEnabled", config.getSecurity().getAutonomy().isEnabled());
        components.put("security", security);

        Map<String, Object> selfHealing = new LinkedHashMap<>();
        selfHealing.put("status", config.getSecurity().getSelfHealing().isEnabled() ? "UP" : "DISABLED");
        selfHealing.put("dryRun", config.getSecurity().getSelfHealing().isDryRun());
        components.put("self-healing", selfHealing);

        return components;
    }

    private Map<String, Object> buildSystemInfo() {
        Map<String, Object> system = new LinkedHashMap<>();
        system.put("javaVersion", System.getProperty("java.version"));
        system.put("availableProcessors", Runtime.getRuntime().availableProcessors());

        long totalMemory = Runtime.getRuntime().totalMemory();
        long freeMemory = Runtime.getRuntime().freeMemory();
        long maxMemory = Runtime.getRuntime().maxMemory();
        long usedMemory = totalMemory - freeMemory;

        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("usedMB", usedMemory / (1024 * 1024));
        memory.put("freeMB", freeMemory / (1024 * 1024));
        memory.put("totalMB", totalMemory / (1024 * 1024));
        memory.put("maxMB", maxMemory / (1024 * 1024));
        memory.put("usagePercent", Math.round((double) usedMemory / maxMemory * 1000) / 10.0);
        system.put("memory", memory);

        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOsBean) {
            system.put("systemCpuLoad", Math.round(sunOsBean.getCpuLoad() * 1000) / 10.0);
            system.put("processCpuLoad", Math.round(sunOsBean.getProcessCpuLoad() * 1000) / 10.0);
        }

        system.put("heapUsedMB", memoryBean.getHeapMemoryUsage().getUsed() / (1024 * 1024));
        system.put("heapMaxMB", memoryBean.getHeapMemoryUsage().getMax() / (1024 * 1024));

        return system;
    }
}
