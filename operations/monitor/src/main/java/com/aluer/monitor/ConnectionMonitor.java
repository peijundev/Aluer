package com.aluer.monitor;

import com.aluer.config.ServerGuardConfig;
import com.aluer.model.AlertEvent;
import com.aluer.model.AlertType;
import com.aluer.service.RconClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class ConnectionMonitor {
    private static final Logger logger = LoggerFactory.getLogger(ConnectionMonitor.class);
    
    private final ServerGuardConfig config;
    private final RconClient rconClient;
    private final Map<String, Integer> ipConnectionCount = new ConcurrentHashMap<>();
    private final Map<String, Long> lastConnectionTime = new ConcurrentHashMap<>();
    private final List<String> bannedIps = Collections.synchronizedList(new ArrayList<>());
    
    private static final Pattern IP_PATTERN = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    public ConnectionMonitor(ServerGuardConfig config) {
        this(config, null);
    }

    @Autowired
    public ConnectionMonitor(ServerGuardConfig config, RconClient rconClient) {
        this.config = config;
        this.rconClient = rconClient;
    }

    public Map<String, Integer> getActiveConnections() {
        Map<String, Integer> connections = new HashMap<>();
        try {
            ProcessBuilder pb = new ProcessBuilder("ss", "-tn", "sport", "=", "25565");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
            
            String line;
            while ((line = reader.readLine()) != null) {
                Matcher matcher = IP_PATTERN.matcher(line);
                if (matcher.find()) {
                    String ip = matcher.group();
                    connections.merge(ip, 1, Integer::sum);
                }
            }
            p.waitFor();
            
        } catch (Exception e) {
            logger.error("Failed to get active connections: {}", e.getMessage());
        }
        return connections;
    }

    public int getTotalConnections() {
        return getActiveConnections().values().stream().mapToInt(Integer::intValue).sum();
    }

    public List<String> detectConnectionFlood() {
        List<String> floodIps = new ArrayList<>();
        Map<String, Integer> connections = getActiveConnections();
        int threshold = config.getMonitor().getConnectionThreshold();
        
        connections.forEach((ip, count) -> {
            if (count > threshold) {
                floodIps.add(ip);
                if (!bannedIps.contains(ip)) {
                    banIp(ip, "Connection flood detected: " + count + " connections");
                }
            }
        });
        
        return floodIps;
    }

    public boolean banIp(String ip, String reason) {
        String rconResult = tryRconCommand("ban-ip " + ip);
        if (rconResult != null) {
            if (!isRconFailure(rconResult)) {
                if (!bannedIps.contains(ip)) {
                    bannedIps.add(ip);
                }
                logger.warn("Banned IP {} - {}", ip, reason);
                return true;
            }
            logger.warn("RCON ban-ip {} failed: {}", ip, rconResult);
            return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("rcon-cli", "ban-ip", ip);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            p.waitFor();
            
            if (p.exitValue() == 0) {
                if (!bannedIps.contains(ip)) {
                    bannedIps.add(ip);
                }
                logger.warn("Banned IP {} - {}", ip, reason);
                return true;
            }
        } catch (Exception e) {
            logger.error("Failed to ban IP {}: {}", ip, e.getMessage());
        }
        return false;
    }

    public boolean unbanIp(String ip) {
        String rconResult = tryRconCommand("pardon-ip " + ip);
        if (rconResult != null) {
            if (!isRconFailure(rconResult)) {
                bannedIps.remove(ip);
                return true;
            }
            logger.warn("RCON pardon-ip {} failed: {}", ip, rconResult);
            return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("rcon-cli", "pardon-ip", ip);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            p.waitFor();
            
            if (p.exitValue() == 0) {
                bannedIps.remove(ip);
                return true;
            }
        } catch (Exception e) {
            logger.error("Failed to unban IP {}: {}", ip, e.getMessage());
        }
        return false;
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
            if (trimmed.startsWith("FAILED:")) {
                return null;
            }
            return trimmed;
        } catch (Exception e) {
            logger.debug("RCON command '{}' failed: {}", command, e.getMessage());
            return null;
        }
    }

    private static boolean isRconFailure(String result) {
        String lower = result.toLowerCase();
        return lower.contains("could not")
                || lower.contains("unknown request")
                || lower.contains("failed")
                || lower.contains("invalid");
    }

    public List<String> getBannedIps() {
        return new ArrayList<>(bannedIps);
    }

    public AlertEvent checkConnectionFlood() {
        List<String> floodIps = detectConnectionFlood();
        if (!floodIps.isEmpty()) {
            AlertEvent alert = new AlertEvent(AlertType.CONNECTION_FLOOD, 
                "Connection flood detected from IPs: " + String.join(", ", floodIps));
            alert.setConfidence(0.95);
            alert.setSuggestedAction("Auto-banned " + floodIps.size() + " IP addresses");
            return alert;
        }
        return null;
    }
}
