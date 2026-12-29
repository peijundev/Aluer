package com.aluer.monitor;

import com.aluer.config.ServerGuardConfig;
import com.aluer.model.AlertEvent;
import com.aluer.model.AlertType;
import com.aluer.model.MetricsData;
import com.aluer.service.RconClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class ResourceMonitor {
    private static final Logger logger = LoggerFactory.getLogger(ResourceMonitor.class);
    
    private final ServerGuardConfig config;
    private final RconClient rconClient;
    /**
     * 最近一次采集是否定位到 Minecraft 服务器进程。
     * 未定位到进程时返回的 MetricsData 只是占位空值（tps/cpu/memory 均为 0），
     * 不能据此触发 TPS_LOW / CPU_HIGH 等阈值告警。
     */
    private volatile boolean processAvailable = true;
    private static final Pattern CPU_PATTERN = Pattern.compile("(\\d+\\.?\\d*)%");
    private static final Pattern MEM_PATTERN = Pattern.compile("(\\d+)kB");
    private static final Pattern TPS_PATTERN = Pattern.compile("(?i)TPS[^:]*:\\s*([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern TICK_AVG_PATTERN = Pattern.compile("(?i)(?:tick\\s*avg|average\\s+time\\s+per\\s+tick)\\s*[:=]?\\s*([0-9]+(?:\\.[0-9]+)?)\\s*ms");
    private static final Pattern MS_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*ms");
    private static final Pattern PLAYERS_PATTERN = Pattern.compile("(\\d+)\\s+of\\s+(?:a\\s+max\\s+of\\s+)?(\\d+)\\s+players");

    public ResourceMonitor(ServerGuardConfig config) {
        this(config, null);
    }

    @Autowired
    public ResourceMonitor(ServerGuardConfig config, RconClient rconClient) {
        this.config = config;
        this.rconClient = rconClient;
    }

    public MetricsData collectMetrics() {
        MetricsData data = new MetricsData();
        
        try {
            String javaProc = findJavaProcess();
            if (javaProc.isEmpty()) {
                processAvailable = false;
                logger.debug("No Java process found for Minecraft");
                return data;
            }
            processAvailable = true;

            data.setCpuUsage(Math.min(100.0, Math.max(0.0, getCpuUsage(javaProc))));
            data.setMemoryUsage(getMemoryUsage(javaProc));
            data.setTps(collectTPS());
            data.setTickTime(collectTickTime());
            data.setConnections(countConnections());
            data.setOnlinePlayers(collectOnlinePlayers());
            
        } catch (Exception e) {
            logger.error("Error collecting metrics: {}", e.getMessage());
        }
        
        return data;
    }

    /**
     * 定位 Minecraft 服务器进程的 PID。
     *
     * 采用 JDK 原生 ProcessHandle API，识别命令行中包含 processName / jarFile
     * 关键词的服务器进程，并排除 Aluer 自身 JVM，返回其 PID 字符串。
     */
    private String findJavaProcess() {
        try {
            return MinecraftProcessDetector.findProcess(config)
                .map(String::valueOf)
                .orElse("");
        } catch (Exception e) {
            return "";
        }
    }

    private double getCpuUsage(String pid) {
        try {
            ProcessBuilder pb = new ProcessBuilder("ps", "-p", pid, "-o", "%cpu");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            List<String> lines = reader.lines().collect(Collectors.toList());
            p.waitFor();
            
            if (lines.size() >= 2) {
                String cpuStr = lines.get(1).trim();
                return Double.parseDouble(cpuStr);
            }
        } catch (Exception e) {
            logger.debug("Failed to get CPU usage: {}", e.getMessage());
        }
        return 0.0;
    }

    private double getMemoryUsage(String pid) {
        try {
            ProcessBuilder pb = new ProcessBuilder("ps", "-p", pid, "-o", "rss=");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String memStr = reader.readLine();
            p.waitFor();
            
            if (memStr != null && !memStr.trim().isEmpty()) {
                long rssKb = Long.parseLong(memStr.trim());
                // 以 Minecraft 进程 RSS 相对宿主机总内存的百分比表示内存占用（上限 100%），
                // 不再误用引擎自身 JVM 堆比例（堆扩容/收缩会产生超过 100% 甚至数万的错误值）。
                long totalMemKb = 0L;
                try {
                    java.lang.management.OperatingSystemMXBean osBean = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
                    if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOsBean) {
                        totalMemKb = sunOsBean.getTotalMemorySize() / 1024;
                    }
                } catch (Throwable ignored) {
                    // 非 HotSpot/受限环境回退
                }
                if (totalMemKb <= 0) {
                    totalMemKb = Runtime.getRuntime().maxMemory() / 1024;
                }
                if (totalMemKb <= 0) return 0.0;
                return Math.max(0.0, Math.min(100.0, (rssKb * 100.0) / totalMemKb));
            }
        } catch (Exception e) {
            logger.debug("Failed to get memory usage: {}", e.getMessage());
        }
        return 0.0;
    }

    private double collectTPS() {
        Double parsed = parseTps(tryRconCommand("tps"));
        if (parsed != null) {
            return parsed;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("rcon-cli", "tps");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String output = reader.readLine();
            p.waitFor();

            parsed = parseTps(output);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception e) {
            logger.debug("Failed to collect TPS via rcon: {}", e.getMessage());
        }
        return 20.0;
    }

    private double collectTickTime() {
        Double parsed = parseTickTime(tryRconCommand("tick"));
        if (parsed != null) {
            return parsed;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("rcon-cli", "tick");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String output = reader.readLine();
            p.waitFor();

            parsed = parseTickTime(output);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception e) {
            logger.debug("Failed to collect tick time: {}", e.getMessage());
        }
        return 0.0;
    }

    private String tryRconCommand(String command) {
        if (rconClient == null || !config.getMinecraft().getRcon().isEnabled()) {
            return null;
        }
        try {
            String result = rconClient.executeCommand(command);
            if (result == null) {
                return null;
            }
            String trimmed = result.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("FAILED:")) {
                return null;
            }
            return trimmed;
        } catch (Exception e) {
            logger.debug("RCON command '{}' failed: {}", command, e.getMessage());
            return null;
        }
    }

    private static String stripFormatting(String raw) {
        return raw == null ? "" : raw.replaceAll("\u00A7.", "");
    }

    static Double parseTps(String raw) {
        if (raw == null) {
            return null;
        }
        String output = stripFormatting(raw);
        if (!output.toUpperCase().contains("TPS")) {
            return null;
        }
        Matcher matcher = TPS_PATTERN.matcher(output);
        if (matcher.find()) {
            try {
                return Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        int colon = output.indexOf(':');
        if (colon >= 0) {
            Matcher number = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)").matcher(output.substring(colon + 1));
            if (number.find()) {
                try {
                    return Double.parseDouble(number.group(1));
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    static Double parseTickTime(String raw) {
        if (raw == null) {
            return null;
        }
        String output = stripFormatting(raw);
        Matcher matcher = TICK_AVG_PATTERN.matcher(output);
        if (matcher.find()) {
            try {
                return Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (output.toLowerCase().contains("tick")) {
            Matcher ms = MS_PATTERN.matcher(output);
            if (ms.find()) {
                try {
                    return Double.parseDouble(ms.group(1));
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private int countConnections() {
        try {
            ProcessBuilder pb = new ProcessBuilder("ss", "-tn");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            long count = reader.lines().filter(line -> line.contains("25565")).count();
            p.waitFor();
            return (int) count;
        } catch (Exception e) {
            logger.debug("Failed to count connections: {}", e.getMessage());
        }
        return 0;
    }

    private int collectOnlinePlayers() {
        Integer parsed = parseOnlinePlayers(tryRconCommand("list"));
        if (parsed != null) {
            return parsed;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("rcon-cli", "list");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String output = reader.readLine();
            p.waitFor();

            parsed = parseOnlinePlayers(output);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception e) {
            logger.debug("Failed to collect online players: {}", e.getMessage());
        }
        return 0;
    }

    static Integer parseOnlinePlayers(String raw) {
        if (raw == null) {
            return null;
        }
        String output = stripFormatting(raw);
        if (!output.toLowerCase().contains("player")) {
            return null;
        }
        Matcher matcher = PLAYERS_PATTERN.matcher(output);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** 最近一次采集是否找到了运行中的 Minecraft 进程；未找到时监控不应产生阈值告警。 */
    public boolean isProcessAvailable() {
        return processAvailable;
    }

    public List<AlertEvent> checkThresholds(MetricsData data) {
        List<AlertEvent> alerts = new ArrayList<>();
        if (!processAvailable) {
            return alerts;
        }

        if (data.getTps() < config.getMonitor().getTpsThreshold()) {
            AlertEvent alert = new AlertEvent(AlertType.TPS_LOW, 
                String.format("TPS %.1f below threshold %d", data.getTps(), config.getMonitor().getTpsThreshold()));
            alert.setConfidence(0.9);
            alerts.add(alert);
        }
        
        if (data.getCpuUsage() > config.getMonitor().getCpuThreshold()) {
            AlertEvent alert = new AlertEvent(AlertType.CPU_HIGH, 
                String.format("CPU %.1f%% above threshold %.0f%%", data.getCpuUsage(), config.getMonitor().getCpuThreshold()));
            alert.setConfidence(0.85);
            alerts.add(alert);
        }
        
        if (data.getMemoryUsage() > config.getMonitor().getMemoryThreshold()) {
            AlertEvent alert = new AlertEvent(AlertType.MEM_HIGH, 
                String.format("Memory %.1f%% above threshold %.0f%%", data.getMemoryUsage(), config.getMonitor().getMemoryThreshold()));
            alert.setConfidence(0.85);
            alerts.add(alert);
        }
        
        return alerts;
    }
}
