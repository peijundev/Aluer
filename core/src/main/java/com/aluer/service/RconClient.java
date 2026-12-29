package com.aluer.service;

import com.aluer.config.ServerGuardConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minecraft RCON 客户端。
 *
 * <p>WHY：本类位于无 Spring 依赖的 core 模块，供监控、惩罚、备份等多模块复用；
 * Spring Bean 的注册由 engine-server 的 CoreBeansConfig 完成。</p>
 *
 * <p>线程安全：所有连接与命令收发都在内部锁内串行执行，避免多个监控线程交叉读写同一连接。
 * 配置变更检测：连接时保存 host/port/password 快照，若 ServerGuardConfig 中的 RCON 配置
 * 发生变化，下一次连接/命令会自动关闭旧连接并使用新配置重连。{@link #close()} 会重置快照并释放连接。</p>
 */
public class RconClient {
    private static final Logger logger = LoggerFactory.getLogger(RconClient.class);

    private static final int RCON_PACKET_ID = 42;
    private static final int RCON_AUTH = 3;
    private static final int RCON_EXEC_COMMAND = 2;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final int MAX_PACKET_LENGTH = 1024 * 1024;

    private final ServerGuardConfig config;
    private final Object lock = new Object();

    private Socket socket;
    private InputStream input;
    private OutputStream output;
    private boolean authenticated = false;

    /** 多实例场景下的独立 RCON 端点覆盖；未设置时使用 ServerGuardConfig。 */
    private String overrideHost;
    private int overridePort;
    private String overridePassword;
    private boolean hasOverride;

    /** 上次成功建立连接时的配置快照，用于检测运行期配置变更。 */
    private String snapshotHost;
    private int snapshotPort;
    private String snapshotPassword;
    private boolean snapshotEnabled;

    private static final Pattern IP_PATTERN = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    public RconClient(ServerGuardConfig config) {
        this.config = config;
    }

    /**
     * 为多实例场景设置独立 RCON 端点（不影响全局 ServerGuardConfig）。
     * 配置变更时下次连接自动使用新端点。
     */
    public synchronized void setEndpoint(String host, int port, String password) {
        this.overrideHost = host == null ? "127.0.0.1" : host.trim();
        this.overridePort = port;
        this.overridePassword = password == null ? "" : password;
        this.hasOverride = true;
        closeInternalLocked();
    }

    /** 移除端点覆盖，恢复使用全局 ServerGuardConfig。 */
    public synchronized void clearEndpoint() {
        this.hasOverride = false;
        this.overrideHost = null;
        this.overridePort = 0;
        this.overridePassword = null;
        closeInternalLocked();
    }

    /**
     * 建立（或复用）RCON 连接并完成认证；配置变化时自动重连。
     */
    public boolean connect() {
        synchronized (lock) {
            return connectLocked();
        }
    }

    private boolean connectLocked() {
        ServerGuardConfig.RconConfig rcon = config.getMinecraft().getRcon();
        boolean enabled = hasOverride || rcon.isEnabled();
        if (!enabled) {
            logger.debug("RCON is disabled");
            closeInternalLocked();
            return false;
        }

        String host;
        int port;
        String password;
        if (hasOverride) {
            host = overrideHost == null || overrideHost.trim().isEmpty() ? "127.0.0.1" : overrideHost.trim();
            port = overridePort;
            password = overridePassword == null ? "" : overridePassword;
        } else {
            host = rcon.getHost() == null || rcon.getHost().trim().isEmpty()
                    ? "localhost" : rcon.getHost().trim();
            port = rcon.getPort();
            password = rcon.getPassword() == null ? "" : rcon.getPassword();
        }

        // 配置快照不一致：运行期配置被更新，关闭旧连接并按新配置重连
        if (snapshotHost != null && (!host.equals(snapshotHost)
                || port != snapshotPort
                || !password.equals(snapshotPassword)
                || snapshotEnabled != enabled)) {
            logger.info("RCON configuration changed, reconnecting to {}:{}", host, port);
            closeInternalLocked();
        }

        if (socket != null && socket.isConnected() && !socket.isClosed() && authenticated) {
            return true;
        }

        // 已存在未认证/半关闭的连接时先清理
        closeInternalLocked();

        if (password.isEmpty()) {
            // 自托管服务端未启动/未配置时后台任务会周期尝试连接，保持 DEBUG 避免刷屏
            logger.debug("RCON password not configured");
            return false;
        }

        try {
            Socket newSocket = new Socket();
            newSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            newSocket.setSoTimeout(READ_TIMEOUT_MS);
            newSocket.setTcpNoDelay(true);

            socket = newSocket;
            input = newSocket.getInputStream();
            output = newSocket.getOutputStream();
            snapshotHost = host;
            snapshotPort = port;
            snapshotPassword = password;
            snapshotEnabled = true;

            if (authenticateLocked(password)) {
                authenticated = true;
                logger.info("RCON connected to {}:{}", host, port);
                return true;
            }

            logger.debug("RCON authentication failed ({}:{})", host, port);
            closeInternalLocked();
            return false;
        } catch (IOException e) {
            logger.debug("RCON connection failed ({}:{}): {}", host, port, e.getMessage());
            closeInternalLocked();
            return false;
        }
    }

    private boolean authenticateLocked(String password) throws IOException {
        sendPacketLocked(RCON_AUTH, password);
        RconPacket response = readPacketLocked();
        if (response == null) {
            return false;
        }
        // Minecraft RCON：认证失败返回 -1；成功返回请求中的 packet id（42）
        return response.id != -1 && response.id == RCON_PACKET_ID;
    }

    /**
     * 执行 RCON 命令。连接不可用时保留历史回退行为：尝试调用系统 rcon-cli。
     */
    public String executeCommand(String command) {
        synchronized (lock) {
            if (!connectLocked()) {
                // RCON 尚未就绪/未配置时静默回退；避免后台监控周期任务刷错误日志。
                logger.debug("RCON not connected, attempting fallback to system command");
                return executeSystemCommand(command);
            }

            try {
                sendPacketLocked(RCON_EXEC_COMMAND, command);
                RconPacket response = readPacketLocked();
                if (response != null) {
                    logger.debug("RCON command '{}' -> {}", command, response.payload);
                    return response.payload;
                }
            } catch (IOException e) {
                logger.error("RCON command failed: {}", e.getMessage());
                closeInternalLocked();
                return executeSystemCommand(command);
            }

            return executeSystemCommand(command);
        }
    }

    private String executeSystemCommand(String command) {
        try {
            ProcessBuilder pb;
            if (command.startsWith("ban-ip") || command.startsWith("pardon-ip")) {
                // -n：sudo 需要密码时立即失败，禁止后台进程占用交互终端输入
                pb = new ProcessBuilder("sudo", "-n", "rcon-cli", command);
            } else {
                pb = new ProcessBuilder("rcon-cli", command);
            }
            pb.redirectErrorStream(true);
            pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            Process p = pb.start();
            String result = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor(5, TimeUnit.SECONDS);
            return result.trim();
        } catch (Exception e) {
            logger.debug("System rcon-cli fallback unavailable: {}", e.getMessage());
            return "FAILED: " + e.getMessage();
        }
    }

    public boolean banIp(String ip) {
        logger.info("Auto-ban IP: {}", ip);
        String result = executeCommand("ban-ip " + ip);
        return result != null && !result.contains("Unknown");
    }

    public boolean banPlayer(String playerName) {
        logger.info("Auto-ban player: {}", playerName);
        String result = executeCommand("ban " + playerName);
        return result != null && !result.contains("Unknown");
    }

    public boolean kickPlayer(String playerName, String reason) {
        logger.info("Kick player: {} - {}", playerName, reason);
        String result = executeCommand("kick " + playerName + " " + reason);
        return result != null;
    }

    public boolean killAllMobs() {
        logger.info("Kill all mobs");
        String result = executeCommand("kill @e[type=!player]");
        return result != null;
    }

    public boolean clearLag() {
        logger.info("Clear lag (removing entities)");
        executeCommand("kill @e[type=item]");
        executeCommand("kill @e[type=experience_orb]");
        executeCommand("kill @e[type=!player]");
        return true;
    }

    public boolean setSpawnRate(int rate) {
        logger.info("Set spawn rate to: {}", rate);
        executeCommand("spawner set spawnrate " + rate);
        return true;
    }

    public boolean enableWhitelist() {
        logger.info("Enable whitelist");
        return executeCommand("whitelist on") != null;
    }

    public boolean disableWhitelist() {
        logger.info("Disable whitelist");
        return executeCommand("whitelist off") != null;
    }

    public boolean restartServer() {
        logger.warn("Triggering server restart via systemctl");
        try {
            ProcessBuilder pb = new ProcessBuilder("sudo", "-n", "systemctl", "restart", config.getMinecraft().getServiceName());
            pb.redirectErrorStream(true);
            pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            Process p = pb.start();
            p.waitFor(30, TimeUnit.SECONDS);
            return p.exitValue() == 0;
        } catch (Exception e) {
            logger.error("Server restart failed: {}", e.getMessage());
            return false;
        }
    }

    public boolean setWorldBorder(int size) {
        logger.info("Set world border to: {}", size);
        String result = executeCommand("worldborder set " + size);
        return result != null;
    }

    public boolean stopServer() {
        logger.warn("Stopping server");
        return executeCommand("stop") != null;
    }

    public String getOnlinePlayers() {
        return executeCommand("list");
    }

    public String getTps() {
        return executeCommand("tps");
    }

    public String getMemory() {
        return executeCommand("memory");
    }

    public String extractIpFromMessage(String message) {
        if (message == null) return null;
        Matcher matcher = IP_PATTERN.matcher(message);
        if (matcher.find()) {
            return matcher.group();
        }
        return null;
    }

    private void sendPacketLocked(int type, String payload) throws IOException {
        if (output == null || socket == null || socket.isClosed()) {
            throw new IOException("RCON connection is not open");
        }
        byte[] payloadBytes = payload == null ? new byte[0] : payload.getBytes(StandardCharsets.UTF_8);
        int length = 4 + 4 + payloadBytes.length + 2;
        ByteBuffer buffer = ByteBuffer.allocate(4 + length);
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(length);
        buffer.putInt(RCON_PACKET_ID);
        buffer.putInt(type);
        buffer.put(payloadBytes);
        buffer.put((byte) 0);
        buffer.put((byte) 0);
        output.write(buffer.array());
        output.flush();
    }

    /**
     * 读取一个完整 RCON 包；EOF 返回 null。
     */
    private RconPacket readPacketLocked() throws IOException {
        if (input == null) {
            return null;
        }
        byte[] lengthBytes = readFully(input, 4);
        if (lengthBytes == null) {
            return null;
        }
        int length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (length < 10 || length > MAX_PACKET_LENGTH) {
            throw new IOException("Invalid RCON packet length: " + length);
        }
        byte[] body = readFully(input, length);
        if (body == null) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
        int id = buffer.getInt();
        int type = buffer.getInt();
        byte[] payloadBytes = new byte[Math.max(0, length - 10)];
        buffer.get(payloadBytes);
        int end = payloadBytes.length;
        while (end > 0 && payloadBytes[end - 1] == 0) {
            end--;
        }
        String payload = new String(payloadBytes, 0, end, StandardCharsets.UTF_8);
        return new RconPacket(id, type, payload);
    }

    private static byte[] readFully(InputStream stream, int count) throws IOException {
        byte[] result = new byte[count];
        int offset = 0;
        while (offset < count) {
            int read = stream.read(result, offset, count - offset);
            if (read < 0) {
                if (offset == 0) {
                    return null;
                }
                throw new IOException("Unexpected EOF while reading RCON packet");
            }
            offset += read;
        }
        return result;
    }

    /**
     * 显式断开连接并重置配置快照；下次使用会重新连接。
     */
    public void disconnect() {
        synchronized (lock) {
            closeInternalLocked();
        }
    }

    public void close() {
        synchronized (lock) {
            closeInternalLocked();
        }
    }

    private void closeInternalLocked() {
        InputStream oldInput = input;
        OutputStream oldOutput = output;
        Socket oldSocket = socket;
        input = null;
        output = null;
        socket = null;
        authenticated = false;
        snapshotHost = null;
        snapshotPort = 0;
        snapshotPassword = null;
        snapshotEnabled = false;

        if (oldOutput != null) {
            try {
                oldOutput.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
        if (oldInput != null) {
            try {
                oldInput.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
        if (oldSocket != null) {
            try {
                oldSocket.close();
            } catch (IOException e) {
                logger.debug("Error closing RCON: {}", e.getMessage());
            }
        }
    }

    public boolean isConnected() {
        synchronized (lock) {
            return socket != null && socket.isConnected() && !socket.isClosed() && authenticated;
        }
    }

    private static final class RconPacket {
        private final int id;
        @SuppressWarnings("unused")
        private final int type;
        private final String payload;

        private RconPacket(int id, int type, String payload) {
            this.id = id;
            this.type = type;
            this.payload = payload;
        }
    }
}
