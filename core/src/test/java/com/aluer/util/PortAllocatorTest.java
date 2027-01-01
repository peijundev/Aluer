package com.aluer.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortAllocatorTest {
    @Test
    void selectsAvailablePortSkippingReservedAndOccupied() throws IOException {
        int occupied;
        try (ServerSocket tcp = new ServerSocket(0)) {
            occupied = tcp.getLocalPort();
            try (DatagramSocket udp = new DatagramSocket(null)) {
                udp.bind(new InetSocketAddress(occupied));
                assertFalse(PortAllocator.isAvailable(occupied), "TCP/UDP 已占用时不能视为可用端口");
                int selected = PortAllocator.selectAvailable(occupied, Set.of());
                assertNotEquals(occupied, selected);
                assertTrue(PortAllocator.isAvailable(selected));
                assertNotEquals(selected, PortAllocator.selectAvailable(occupied, Set.of(selected)));
            }
        }
    }

    @Test
    void keepsPreferredPortWhenFree() throws IOException {
        int free;
        try (ServerSocket tcp = new ServerSocket(0)) {
            free = tcp.getLocalPort();
        }
        // TCP 与 UDP 同时探测；若临时被外部进程占用则跳过该断言目标，改为验证返回有效空闲端口。
        int selected = PortAllocator.selectAvailable(free, Set.of());
        if (PortAllocator.isAvailable(free)) {
            assertEquals(free, selected);
        } else {
            assertTrue(PortAllocator.isAvailable(selected));
        }
    }
}
