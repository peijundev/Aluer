package com.aluer.agent.forge;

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
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.ItemFishedEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Forge 服务端 Agent 运行时。 */
public final class ForgeAgentRuntime {
    private static final ForgeAgentRuntime INSTANCE = new ForgeAgentRuntime();
    private static final Logger LOGGER = LoggerFactory.getLogger("AluerForgeAgent");

    private volatile MinecraftServer server;
    private volatile AgentClient client;
    private volatile AgentCommandDispatcher dispatcher;
    private volatile ForgeCommandBackend backend;
    private final ChatGuard chatGuard = new ChatGuard();
    private final AgentEventPayloads.AttackTracker attackTracker = new AgentEventPayloads.AttackTracker();
    private final Map<UUID, Vec3> lastPositions = new ConcurrentHashMap<>();
    private long startedAtMillis;
    private int tickCounter;
    private boolean registered;

    private ForgeAgentRuntime() {}

    public static ForgeAgentRuntime getInstance() {
        return INSTANCE;
    }

    // TODO(aluer-agent-parity): 接入物品栏点击/拖拽与告示牌长度拦截事件（Forge/NeoForge 需事件总线或 Mixin 补齐）。
    public synchronized void register() {
        if (registered) return;
        registered = true;
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        this.server = event.getServer();
        this.startedAtMillis = System.currentTimeMillis();
        startClientIfNeeded(server);
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        AgentClient c = client;
        client = null;
        if (c != null) c.disconnect();
    }

    private synchronized void startClientIfNeeded(MinecraftServer srv) {
        if (client != null || srv == null) return;
        Path configPath = FMLPaths.CONFIGDIR.get().resolve(AgentJsonConfig.FILE_NAME);
        AgentConfig config = AgentJsonConfig.INSTANCE.loadOrCreate(configPath);
        this.backend = new ForgeCommandBackend(srv, LOGGER);
        this.dispatcher = new AgentCommandDispatcher(backend);
        AgentClient created = AgentClients.create(
            config,
            (command, requestId) -> dispatcher.handle(command),
            () -> new AgentRuntimeInfo("6.0.0", srv.getServerVersion(), "Forge", srv.getPort()),
            () -> new AgentHeartbeatMetrics(sampleTps(srv), srv.getPlayerCount())
        );
        this.client = created;
        created.connect();
        LOGGER.info("Aluer Forge Agent 已启动: agentId={} engine={}", config.getAgentId(), config.getServerUrl());
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent.Post event) {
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
                c.sendMetrics(new AgentMetricsPayload(tps, online, online, null, tickTime, "forge", uptime));
            }
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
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

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        chatGuard.clear(player.getUUID());
        lastPositions.remove(player.getUUID());
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_QUIT, AgentEventPayloads.INSTANCE.playerQuit(
                player.getScoreboardName(), player.getUUID().toString()));
        }
    }

    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent.Post event) {
        if (!(event.player instanceof ServerPlayer player)) return;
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

    @SubscribeEvent
    public void onLivingAttack(LivingAttackEvent event) {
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

    @SubscribeEvent
    public void onLivingDamage(LivingDamageEvent event) {
        LivingEntity entity = event.getEntity();
        DamageSource source = event.getSource();
        if (entity instanceof ServerPlayer player) {
            String cause = source.getMsgId();
            double fall = player.fallDistance;
            if (cause.toLowerCase(Locale.ROOT).contains("fall")) {
                AgentClient c = client;
                if (c != null) {
                    c.sendEvent(AgentEvents.PLAYER_DAMAGE, AgentEventPayloads.INSTANCE.playerDamage(
                        player.getScoreboardName(), cause, event.getAmount(), fall));
                    if (AgentEventPayloads.INSTANCE.isNoFall(fall, event.getAmount())) {
                        sendAlert("SECURITY_NOFALL",
                            "玩家 " + player.getScoreboardName() + " 坠落 "
                                + String.format(Locale.ROOT, "%.1f", fall) + " 方块但伤害仅 "
                                + String.format(Locale.ROOT, "%.1f", event.getAmount()),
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
                    victimUuid, distance, angle, event.getAmount(), cps));
                if (AgentEventPayloads.INSTANCE.isAutoClicker(cps)) {
                    sendAlert("SECURITY_AUTO_CLICKER",
                        "Agent 检测：玩家 " + sp.getScoreboardName() + " CPS ≈ "
                            + String.format(Locale.ROOT, "%.0f", cps),
                        0.75, sp.getScoreboardName());
                }
            }
        }
    }

    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event) {
        Entity attacker = event.getSource().getEntity();
        if (!(attacker instanceof ServerPlayer killer)) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.COMBAT_DEATH, AgentEventPayloads.INSTANCE.combatDeath(
                killer.getScoreboardName(), event.getEntity().getName().getString(), entityType(event.getEntity())));
        }
    }

    @SubscribeEvent
    public void onChat(ServerChatEvent event) {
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

    @SubscribeEvent
    public void onCommand(CommandEvent event) {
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

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        ForgeCommandRegistrar.register(event.getDispatcher());
    }

    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            String material = BuiltInRegistries.BLOCK.getKey(event.getState().getBlock()).toString();
            c.sendEvent(AgentEvents.BLOCK_BREAK, blockChange(
                player.getScoreboardName(), material, event.getPos(), levelName(player.serverLevel())));
        }
    }

    @SubscribeEvent
    public void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            String material = BuiltInRegistries.BLOCK.getKey(event.getPlacedBlock().getBlock()).toString();
            c.sendEvent(AgentEvents.BLOCK_PLACE, blockChange(
                player.getScoreboardName(), material, event.getPos(), levelName(player.serverLevel())));
        }
    }

    @SubscribeEvent
    public void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof ItemEntity) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.ENTITY_SPAWN, AgentEventPayloads.INSTANCE.entitySpawn(
                entityType(event.getEntity()), levelName(event.getLevel())));
        }
    }

    @SubscribeEvent
    public void onPickup(PlayerEvent.ItemPickupEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.ENTITY_PICKUP, AgentEventPayloads.INSTANCE.entityPickup(
                player.getScoreboardName(), BuiltInRegistries.ITEM.getKey(event.getStack().getItem()).toString()));
        }
    }

    @SubscribeEvent
    public void onFished(ItemFishedEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_FISH, AgentEventPayloads.INSTANCE.playerFish(
                player.getScoreboardName(), "CAUGHT_FISH"));
        }
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        AgentClient c = client;
        if (c != null) {
            var pos = event.getChunk().getPos();
            c.sendEvent(AgentEvents.CHUNK_LOAD, AgentEventPayloads.INSTANCE.chunkLoad(
                levelName(event.getLevel()), pos.x, pos.z, event.isNewChunk()));
        }
    }

    @SubscribeEvent
    public void onChunkUnload(ChunkEvent.Unload event) {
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
        return String.valueOf(level);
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
