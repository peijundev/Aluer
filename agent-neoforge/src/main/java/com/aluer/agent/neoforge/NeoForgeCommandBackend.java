package com.aluer.agent.neoforge;

import com.aluer.agent.plugin.common.ServerCommandBackend;
import com.aluer.agent.plugin.common.SpawnRateState;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import org.slf4j.Logger;

/** NeoForge 服务端命令后端（Mojang 映射 API）。 */
final class NeoForgeCommandBackend implements ServerCommandBackend {
    private final MinecraftServer server;
    private final Logger logger;
    private volatile int spawnRate = 5;

    NeoForgeCommandBackend(MinecraftServer server, Logger logger) {
        this.server = server;
        this.logger = logger;
    }

    private boolean execute(String command) {
        try {
            var dispatcher = server.getCommands().getDispatcher();
            var parsed = dispatcher.parse(command, server.createCommandSourceStack());
            int result = dispatcher.execute(parsed);
            return result > 0;
        } catch (Throwable error) {
            logger.warn("[命令执行] 控制台命令失败 '{}': {}", command, error.getMessage());
            return false;
        }
    }

    @Override
    public boolean banPlayer(String target, String reason) {
        return execute("ban " + target + " " + reason);
    }

    @Override
    public boolean banIp(String target, String reason) {
        if (!execute("ban-ip " + target + " " + reason)) return false;
        for (ServerPlayer player : server.getPlayerList().getPlayersWithAddress(target)) {
            try {
                player.connection.disconnect(Component.literal(reason));
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    @Override
    public boolean kickPlayer(String target, String reason) {
        ServerPlayer player = server.getPlayerList().getPlayerByName(target);
        if (player == null) return false;
        player.connection.disconnect(Component.literal(reason));
        return true;
    }

    @Override
    public int clearDroppedItems() {
        int removed = 0;
        for (ServerLevel world : server.getAllLevels()) {
            for (Entity entity : world.getAllEntities()) {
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
        boolean applied = SpawnRateState.setRate(rate, "net.minecraft.world.entity.MobCategory", "getMaxInstancesPerChunk", "max");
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
        server.getPlayerList().setUsingWhiteList(enabled);
        return true;
    }

    @Override
    public boolean isWhitelistEnabled() {
        return server.getPlayerList().isUsingWhitelist();
    }

    @Override
    public void broadcast(String message) {
        server.getPlayerList().broadcastSystemMessage(Component.literal(message), false);
    }

    @Override
    public boolean saveAllWorlds() {
        try {
            return server.saveEverything(false, true, true);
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
