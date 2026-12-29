package com.aluer.monitor;

import com.aluer.config.ServerGuardConfig;
import com.aluer.model.AlertType;
import com.aluer.model.MetricsData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 Minecraft 进程未运行时的监控行为：
 * 占位空指标（TPS 0.0）不得触发 TPS_LOW 等阈值告警，进程可用时阈值逻辑保持生效。
 */
class ResourceMonitorIdleTest {

    private static void setProcessAvailable(ResourceMonitor monitor, boolean available) throws Exception {
        Field field = ResourceMonitor.class.getDeclaredField("processAvailable");
        field.setAccessible(true);
        field.setBoolean(monitor, available);
    }

    @Test
    void noThresholdAlertsWhenServerProcessUnavailable() throws Exception {
        ServerGuardConfig config = new ServerGuardConfig();
        ResourceMonitor monitor = new ResourceMonitor(config, null);
        setProcessAvailable(monitor, false);

        MetricsData empty = new MetricsData();
        assertFalse(monitor.isProcessAvailable());
        assertTrue(monitor.checkThresholds(empty).isEmpty(),
                "服务端未启动时占位指标不应产生 TPS_LOW 等误报告警");
    }

    @Test
    void tpsThresholdStillWorksWhenProcessAvailable() throws Exception {
        ServerGuardConfig config = new ServerGuardConfig();
        ResourceMonitor monitor = new ResourceMonitor(config, null);
        setProcessAvailable(monitor, true);

        MetricsData degraded = new MetricsData();
        degraded.setTps(0.0);
        degraded.setCpuUsage(5.0);
        degraded.setMemoryUsage(5.0);
        var alerts = monitor.checkThresholds(degraded);
        assertTrue(monitor.isProcessAvailable());
        assertTrue(alerts.stream().anyMatch(a -> a.getType() == AlertType.TPS_LOW),
                "进程可用时应保留 TPS_LOW 阈值告警");
    }
}
