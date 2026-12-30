package com.aluer.agent.neoforge;

import com.aluer.agent.plugin.client.AgentClient;
import com.aluer.agent.plugin.client.AgentHeartbeatMetrics;
import com.aluer.agent.plugin.client.AgentRuntimeInfo;
import com.aluer.agent.plugin.common.AgentClients;
import com.aluer.agent.plugin.common.AgentCommandDispatcher;
import com.aluer.agent.plugin.common.AgentEventPayloads;
import com.aluer.agent.plugin.common.AgentJsonConfig;
import com.aluer.agent.plugin.common.ChatDecision;
import com.aluer.agent.plugin.common.ChatGuard;
import com.aluer.agent.plugin.config.AgentConfig;
import com.aluer.protocol.agent.AgentEvents;
import com.aluer.protocol.agent.AgentMetricsPayload;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.ItemFishedEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** NeoForge 服务端 Agent 运行时。 */
public final class NeoForgeAgentRuntime {
    private static final NeoForgeAgentRuntime INSTANCE = new NeoForgeAgentRuntime();
    private static final Logger LOGGER = LoggerFactory.getLogger("AluerNeoForgeAgent");

    private volatile MinecraftServer server;
    private volatile AgentClient client;
    private volatile AgentCommandDispatcher dispatcher;
    private volatile NeoForgeCommandBackend backend;
    private final ChatGuard chatGuard = new ChatGuard();
    private final AgentEventPayloads.AttackTracker attackTracker = new AgentEventPayloads.AttackTracker();
    private final Map<UUID, Vec3> lastPositions = new ConcurrentHashMap<>();
    private long startedAtMillis;
    private int tickCounter;
    private boolean registered;

    private NeoForgeAgentRuntime() {}

    public static NeoForgeAgentRuntime getInstance() {
        return INSTANCE;
    }

    // TODO(aluer-agent-parity): 接入物品栏点击/拖拽与告示牌长度拦截事件（Forge/NeoForge 需事件总线或 Mixin 补齐）。
    public synchronized void register() {
        if (registered) return;
        registered = true;
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerTick);
        NeoForge.EVENT_BUS.addListener(this::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(this::onIncomingDamage);
        NeoForge.EVENT_BUS.addListener(this::onDamagePost);
        NeoForge.EVENT_BUS.addListener(this::onDeath);
        NeoForge.EVENT_BUS.addListener(this::onChat);
        NeoForge.EVENT_BUS.addListener(this::onCommand);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onBlockBreak);
        NeoForge.EVENT_BUS.addListener(this::onBlockPlace);
        NeoForge.EVENT_BUS.addListener(this::onEntityJoin);
        NeoForge.EVENT_BUS.addListener(this::onPickup);
        NeoForge.EVENT_BUS.addListener(this::onFished);
        NeoForge.EVENT_BUS.addListener(this::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(this::onChunkUnload);
    }

    private synchronized void onServerStarted(ServerStartedEvent event) {
        this.server = event.getServer();
        this.startedAtMillis = System.currentTimeMillis();
        startClientIfNeeded(server);
    }

    private synchronized void onServerStopping(ServerStoppingEvent event) {
        AgentClient c = client;
        client = null;
        if (c != null) c.disconnect();
    }

    private synchronized void startClientIfNeeded(MinecraftServer srv) {
        if (client != null || srv == null) return;
        Path configPath = FMLPaths.CONFIGDIR.get().resolve(AgentJsonConfig.FILE_NAME);
        AgentConfig config = AgentJsonConfig.INSTANCE.loadOrCreate(configPath);
        this.backend = new NeoForgeCommandBackend(srv, LOGGER);
        this.dispatcher = new AgentCommandDispatcher(backend);
        AgentClient created = AgentClients.create(
            config,
            (command, requestId) -> dispatcher.handle(command),
            () -> new AgentRuntimeInfo("6.0.0", srv.getServerVersion(), "NeoForge", srv.getPort()),
            () -> new AgentHeartbeatMetrics(sampleTps(srv), srv.getPlayerCount())
        );
        this.client = created;
        created.connect();
        LOGGER.info("Aluer NeoForge Agent 已启动: agentId={} engine={}", config.getAgentId(), config.getServerUrl());
    }

    private void onServerTick(ServerTickEvent.Post event) {
        tickCounter++;
        if (tickCounter >= 300) {
            tickCounter = 0;
            AgentClient c = client;
            MinecraftServer srv = server;
            if (c != null && srv != null && c.isAuthenticated()) {
                double tps = sampleTps(srv);
                int online = srv.getPlayerCount();
                double tickTime = tps > 0.0 ? 50.0 / tps : 50.0;
                long uptime = Math.max(0L, (System.currentTimeMillis() - startedAtMillis) / 1000L);
                c.sendMetrics(new AgentMetricsPayload(tps, online, online, null, tickTime, "neoforge", uptime));
            }
        }
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c == null) return;
        Vec3 pos = player.position();
        c.sendEvent(AgentEvents.PLAYER_JOIN, AgentEventPayloads.INSTANCE.playerJoin(
            player.getScoreboardName(), player.getUUID().toString(), player.getIpAddress(),
            levelName(player.serverLevel()), pos.x, pos.y, pos.z,
            player.hasPermissions(2), player.connection.latency()));
        lastPositions.put(player.getUUID(), pos);
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        chatGuard.clear(player.getUUID());
        lastPositions.remove(player.getUUID());
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_QUIT, AgentEventPayloads.INSTANCE.playerQuit(
                player.getScoreboardName(), player.getUUID().toString()));
        }
    }

    private void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        Vec3 to = player.position();
        Vec3 from = lastPositions.put(player.getUUID(), to);
        if (from == null) return;
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        if (dx == 0.0 && dy == 0.0 && dz == 0.0) return;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        GameType mode = player.gameMode.getGameModeForPlayer();
        boolean inVehicle = player.isPassenger();
        if (horizontal > 16.0) {
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.PLAYER_TELEPORT, AgentEventPayloads.INSTANCE.playerTeleport(
                    player.getScoreboardName(), from.x, from.y, from.z, to.x, to.y, to.z, "UNKNOWN"));
            }
            return;
        }
        if (horizontal > AgentEventPayloads.MAX_INSTANT_SPEED &&
            mode == GameType.SURVIVAL && !player.isFallFlying() && !inVehicle) {
            sendAlert("SECURITY_SPEED",
                "即时拦截：玩家 " + player.getScoreboardName() + " 水平速度 "
                    + String.format(Locale.ROOT, "%.3f", horizontal) + " blocks/tick",
                0.95, player.getScoreboardName());
        }
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_MOVE, AgentEventPayloads.INSTANCE.playerMove(
                player.getScoreboardName(), player.getUUID().toString(),
                from.x, from.y, from.z, to.x, to.y, to.z,
                dx, dy, dz, horizontal, player.getYRot(), player.getXRot(),
                player.getAbilities().flying, player.isFallFlying(), player.isSprinting(),
                player.isShiftKeyDown(), player.isInWater(), player.onGround(),
                mode.getName(), inVehicle));
        }
    }

    private void onIncomingDamage(LivingIncomingDamageEvent event) {
        Entity attacker = event.getSource().getEntity();
        if (!(attacker instanceof ServerPlayer sp) || attacker == event.getEntity()) return;
        double distance = sp.position().distanceTo(event.getEntity().position());
        if (AgentEventPayloads.INSTANCE.isReach(distance)) {
            event.setCanceled(true);
            sendAlert("SECURITY_REACH",
                "即时拦截：玩家 " + sp.getScoreboardName() + " 攻击距离 "
                    + String.format(Locale.ROOT, "%.2f", distance) + " 方块",
                0.95, sp.getScoreboardName());
        }
    }

    private void onDamagePost(LivingDamageEvent.Post event) {
        LivingEntity entity = event.getEntity();
        DamageSource source = event.getSource();
        if (entity instanceof ServerPlayer player) {
            String cause = source.getMsgId();
            double fall = player.fallDistance;
            if (cause.toLowerCase(Locale.ROOT).contains("fall")) {
                AgentClient c = client;
                if (c != null) {
                    c.sendEvent(AgentEvents.PLAYER_DAMAGE, AgentEventPayloads.INSTANCE.playerDamage(
                        player.getScoreboardName(), cause, event.getNewDamage(), fall));
                    if (AgentEventPayloads.INSTANCE.isNoFall(fall, event.getNewDamage())) {
                        sendAlert("SECURITY_NOFALL",
                            "玩家 " + player.getScoreboardName() + " 坠落 "
                                + String.format(Locale.ROOT, "%.1f", fall) + " 方块但伤害仅 "
                                + String.format(Locale.ROOT, "%.1f", event.getNewDamage()),
                            0.85, player.getScoreboardName());
                    }
                }
                return;
            }
        }
        Entity attacker = source.getEntity();
        if (attacker instanceof ServerPlayer sp) {
            Vec3 aPos = sp.position();
            Vec3 vPos = entity.position();
            double distance = aPos.distanceTo(vPos);
            double angle = Math.toDegrees(Math.atan2(vPos.z - aPos.z, vPos.x - aPos.x));
            double cps = attackTracker.record(sp.getUUID());
            String victimName = entity.getName().getString();
            String victimType = entityType(entity);
            String victimUuid = entity instanceof ServerPlayer vp ? vp.getUUID().toString() : "";
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.COMBAT_ATTACK, AgentEventPayloads.INSTANCE.combatAttack(
                    sp.getScoreboardName(), sp.getUUID().toString(), victimName, victimType,
                    victimUuid, distance, angle, event.getNewDamage(), cps));
                if (AgentEventPayloads.INSTANCE.isAutoClicker(cps)) {
                    sendAlert("SECURITY_AUTO_CLICKER",
                        "Agent 检测：玩家 " + sp.getScoreboardName() + " CPS ≈ "
                            + String.format(Locale.ROOT, "%.0f", cps),
                        0.75, sp.getScoreboardName());
                }
            }
        }
    }

    private void onDeath(LivingDeathEvent event) {
        Entity attacker = event.getSource().getEntity();
        if (!(attacker instanceof ServerPlayer killer)) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.COMBAT_DEATH, AgentEventPayloads.INSTANCE.combatDeath(
                killer.getScoreboardName(), event.getEntity().getName().getString(), entityType(event.getEntity())));
        }
    }

    private void onChat(ServerChatEvent event) {
        ServerPlayer player = event.getPlayer();
        String content = event.getRawText();
        ChatDecision decision = chatGuard.inspect(player.getUUID(), content);
        if (decision != ChatDecision.ALLOW) {
            event.setCanceled(true);
            String name = player.getScoreboardName();
            switch (decision) {
                case IP_ADVERTISEMENT -> sendAlert("CHAT_ADVERTISEMENT", "即时拦截：玩家 " + name + " 发送疑似IP地址", 0.9, name);
                case PHISHING -> sendAlert("CHAT_PHISHING", "即时拦截：玩家 " + name + " 发送外部链接", 0.85, name);
                case FLOOD -> sendAlert("CHAT_FLOOD", "即时拦截：玩家 " + name + " 聊天刷屏", 0.8, name);
                default -> {}
            }
            return;
        }
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_CHAT, AgentEventPayloads.INSTANCE.playerChat(
                player.getScoreboardName(), player.getUUID().toString(), content));
        }
    }

    private void onCommand(CommandEvent event) {
        String raw = event.getParseResults().getReader().getString();
        CommandSourceStack source = event.getParseResults().getContext().getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) return;
        if (AgentEventPayloads.INSTANCE.isBlockedCommand(raw)) {
            event.setCanceled(true);
            sendAlert("COMMAND_ABUSE", "即时拦截：玩家 " + player.getScoreboardName() + " 命令注入尝试",
                0.95, player.getScoreboardName());
            return;
        }
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_COMMAND, AgentEventPayloads.INSTANCE.playerCommand(
                player.getScoreboardName(), raw, player.hasPermissions(2)));
        }
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        NeoForgeCommandRegistrar.register(event.getDispatcher());
    }

    private void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            String material = BuiltInRegistries.BLOCK.getKey(event.getState().getBlock()).toString();
            c.sendEvent(AgentEvents.BLOCK_BREAK, blockChange(
                player.getScoreboardName(), material, event.getPos(), levelName(player.serverLevel())));
        }
    }

    private void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            String material = BuiltInRegistries.BLOCK.getKey(event.getPlacedBlock().getBlock()).toString();
            c.sendEvent(AgentEvents.BLOCK_PLACE, blockChange(
                player.getScoreboardName(), material, event.getPos(), levelName(player.serverLevel())));
        }
    }

    private void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof ItemEntity) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.ENTITY_SPAWN, AgentEventPayloads.INSTANCE.entitySpawn(
                entityType(event.getEntity()), levelName(event.getLevel())));
        }
    }

    private void onPickup(ItemEntityPickupEvent.Post event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        ItemEntity item = event.getItemEntity();
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.ENTITY_PICKUP, AgentEventPayloads.INSTANCE.entityPickup(
                player.getScoreboardName(), BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString()));
        }
    }

    private void onFished(ItemFishedEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_FISH, AgentEventPayloads.INSTANCE.playerFish(
                player.getScoreboardName(), "CAUGHT_FISH"));
        }
    }

    private void onChunkLoad(ChunkEvent.Load event) {
        AgentClient c = client;
        if (c != null) {
            var pos = event.getChunk().getPos();
            c.sendEvent(AgentEvents.CHUNK_LOAD, AgentEventPayloads.INSTANCE.chunkLoad(
                levelName(event.getLevel()), pos.x, pos.z, event.isNewChunk()));
        }
    }

    private void onChunkUnload(ChunkEvent.Unload event) {
        AgentClient c = client;
        if (c != null) {
            var pos = event.getChunk().getPos();
            c.sendEvent(AgentEvents.CHUNK_UNLOAD, AgentEventPayloads.INSTANCE.chunkUnload(
                levelName(event.getLevel()), pos.x, pos.z));
        }
    }

    public AgentClient getClient() { return client; }
    public AgentCommandDispatcher getDispatcher() { return dispatcher; }

    public void sendAlert(String type, String message, double confidence, String source) {
        AgentClient c = client;
        if (c != null) c.sendAlert(type, message, confidence, source);
    }

    public double sampleTps(MinecraftServer srv) {
        try {
            long avgNanos = srv.getAverageTickTimeNanos();
            if (avgNanos <= 0L) return 20.0;
            return Math.max(0.0, Math.min(20.0, 1_000_000_000.0 / avgNanos));
        } catch (Throwable ignored) {
            return 20.0;
        }
    }

    private static String levelName(ServerLevel level) {
        return level.dimension().location().toString();
    }

    private static String levelName(net.minecraft.world.level.LevelAccessor level) {
        if (level instanceof ServerLevel sl) return sl.dimension().location().toString();
        return level.toString();
    }

    private static String entityType(Entity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
    }

    private static kotlinx.serialization.json.JsonObject blockChange(
        String playerName, String material, BlockPos pos, String world
    ) {
        return AgentEventPayloads.INSTANCE.blockChange(
            playerName, material, pos.getX(), pos.getY(), pos.getZ(), world);
    }
}
