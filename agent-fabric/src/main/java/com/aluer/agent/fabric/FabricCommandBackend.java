package com.aluer.agent.fabric;

import com.aluer.agent.plugin.common.ServerCommandBackend;
import com.aluer.agent.plugin.common.SpawnRateState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import org.slf4j.Logger;

/** Fabric 服务端命令后端：通过服务端控制台命令与原生 API 执行受控命令。 */
final class FabricCommandBackend implements ServerCommandBackend {
    private final MinecraftServer server;
    private final Logger logger;
    private volatile int spawnRate = 5;

    FabricCommandBackend(MinecraftServer server, Logger logger) {
        this.server = server;
        this.logger = logger;
    }

    private boolean execute(String command) {
        try {
            var dispatcher = server.getCommandManager().getDispatcher();
            var parsed = dispatcher.parse(command, server.getCommandSource());
            int result = dispatcher.execute(parsed);
            return result > 0;
        } catch (Throwable error) {
            logger.warn("[命令执行] 控制台命令失败 '{}': {}", command, error.getMessage());
            return false;
        }
    }

    @Override
    public boolean banPlayer(String target, String reason) {
        boolean ok = execute("ban " + target + " " + reason);
        if (ok) logger.info("[命令执行] 玩家 {} 已封禁，原因: {}", target, reason);
        return ok;
    }

    @Override
    public boolean banIp(String target, String reason) {
        boolean ok = execute("ban-ip " + target + " " + reason);
        if (!ok) return false;
        int kicked = 0;
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayersByIp(target)) {
            try {
                player.networkHandler.disconnect(Text.literal(reason));
                kicked++;
            } catch (Throwable ignored) {
            }
        }
        logger.info("[命令执行] IP {} 已封禁，原因: {}，踢出在线玩家 {} 名", target, reason, kicked);
        return true;
    }

    @Override
    public boolean kickPlayer(String target, String reason) {
        ServerPlayerEntity player = server.getPlayerManager().getPlayer(target);
        if (player == null) return false;
        player.networkHandler.disconnect(Text.literal(reason));
        return true;
    }

    @Override
    public int clearDroppedItems() {
        int removed = 0;
        for (ServerWorld world : server.getWorlds()) {
            for (Entity entity : world.iterateEntities()) {
                if (entity instanceof ItemEntity item && item.isAlive()) {
                    item.discard();
                    removed++;
                }
            }
        }
        return removed;
    }

    @Override
    public boolean setSpawnRate(int rate) {
        boolean applied = SpawnRateState.setRate(rate, "net.minecraft.entity.SpawnGroup", "getCapacity", "capacity");
        if (applied) {
            this.spawnRate = rate;
            logger.info("[命令执行] 生物生成上限已按速率 {} 调整（x{}）", rate, SpawnRateState.multiplier(rate));
        } else {
            logger.warn("[命令执行] 调整生物生成上限失败: rate={}", rate);
        }
        return applied;
    }

    public int getSpawnRate() {
        return spawnRate;
    }

    @Override
    public boolean setWhitelist(boolean enabled) {
        server.getPlayerManager().setWhitelistEnabled(enabled);
        return true;
    }

    @Override
    public boolean isWhitelistEnabled() {
        return server.getPlayerManager().isWhitelistEnabled();
    }

    @Override
    public void broadcast(String message) {
        server.getPlayerManager().broadcast(Text.literal(message), false);
    }

    @Override
    public boolean saveAllWorlds() {
        try {
            return server.saveAll(false, true, true);
        } catch (Throwable error) {
            logger.warn("[命令执行] 保存世界失败: {}", error.getMessage());
            return false;
        }
    }

    @Override
    public boolean executeConsoleCommand(String command) {
        return execute(command);
    }

    @Override
    public void logInfo(String message) {
        logger.info(message);
    }

    @Override
    public void logWarning(String message) {
        logger.warn(message);
    }
}
