package com.aluer.util;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * 部署端口探测与自动分配工具。
 *
 * <p>WHY：仅检查其他 Aluer 实例记录无法发现本机被外部进程占用的端口，导致服务端安装完成后才在
 * bind 阶段失败。部署前同时探测 TCP 与 UDP 绑定能力，遇到首选端口被占用时自动向后查找空闲端口。</p>
 */
public final class PortAllocator {
    public static final int MIN_PORT = 1;
    public static final int MAX_PORT = 65535;
    private static final int MIN_AUTO_PORT = 1024;

    private PortAllocator() {
    }

    /** 端口当前是否可同时用于 TCP 与 UDP 绑定。 */
    public static boolean isAvailable(int port) {
        if (port < MIN_PORT || port > MAX_PORT) return false;
        return isTcpAvailable(port) && isUdpAvailable(port);
    }

    public static boolean isTcpAvailable(int port) {
        if (port < MIN_PORT || port > MAX_PORT) return false;
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(port));
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean isUdpAvailable(int port) {
        if (port < MIN_PORT || port > MAX_PORT) return false;
        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(port));
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    /**
     * 优先使用 preferred；若它已保留、已被本机进程占用或不满足额外条件，则从其后的端口开始查找，
     * 到 65535 后回绕到 1024 继续尝试。
     */
    public static int selectAvailable(int preferred, Set<Integer> reserved) {
        return selectAvailable(preferred, reserved, port -> true);
    }

    public static int selectAvailable(int preferred, Set<Integer> reserved, IntPredicate extraCheck) {
        Set<Integer> safeReserved = reserved == null ? Set.of() : reserved;
        IntPredicate check = extraCheck == null ? port -> true : extraCheck;
        if (isUsable(preferred, safeReserved, check)) return preferred;

        int start = preferred >= MIN_AUTO_PORT && preferred <= MAX_PORT ? preferred : MIN_AUTO_PORT - 1;
        for (int offset = 1; offset <= MAX_PORT; offset++) {
            int candidate = start + offset;
            if (candidate > MAX_PORT) {
                candidate = MIN_AUTO_PORT + (candidate - MAX_PORT - 1);
            }
            if (candidate < MIN_AUTO_PORT || candidate > MAX_PORT) continue;
            if (isUsable(candidate, safeReserved, check)) return candidate;
        }
        throw new IllegalStateException("无法找到可用端口");
    }

    private static boolean isUsable(int port, Set<Integer> reserved, IntPredicate extraCheck) {
        if (port < MIN_PORT || port > MAX_PORT) return false;
        if (reserved.contains(port)) return false;
        if (!extraCheck.test(port)) return false;
        return isAvailable(port);
    }
}
