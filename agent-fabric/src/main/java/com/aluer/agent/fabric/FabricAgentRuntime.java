package com.aluer.agent.fabric;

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
import com.aluer.protocol.agent.AgentCommandPayload;
import com.aluer.protocol.agent.AgentCommandResultPayload;
import com.aluer.protocol.agent.AgentEvents;
import com.aluer.protocol.agent.AgentMetricsPayload;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.message.MessageType;
import net.minecraft.network.message.SignedMessage;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.chunk.WorldChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Fabric 服务端 Agent 运行时：生命周期、事件监听、指标、命令桥与游戏内命令。 */
public final class FabricAgentRuntime {
    private static final FabricAgentRuntime INSTANCE = new FabricAgentRuntime();
    private static final Logger LOGGER = LoggerFactory.getLogger("AluerFabricAgent");

    private volatile MinecraftServer server;
    private volatile AgentClient client;
    private volatile AgentCommandDispatcher dispatcher;
    private volatile FabricCommandBackend backend;
    private final ChatGuard chatGuard = new ChatGuard();
    private final AgentEventPayloads.AttackTracker attackTracker = new AgentEventPayloads.AttackTracker();
    private long startedAtMillis;
    private int tickCounter;
    private volatile boolean eventsRegistered;

    private FabricAgentRuntime() {}

    public static FabricAgentRuntime getInstance() {
        return INSTANCE;
    }

    public void registerEvents() {
        if (eventsRegistered) return;
        eventsRegistered = true;

        ServerLifecycleEvents.SERVER_STARTED.register(s -> start(s));
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> stop());

        ServerPlayConnectionEvents.JOIN.register((handler, sender, srv) -> {
            ServerPlayerEntity player = handler.player;
            startClientIfNeeded(srv);
            AgentClient c = client;
            if (c == null) return;
            Vec3d pos = player.getPos();
            c.sendEvent(AgentEvents.PLAYER_JOIN, AgentEventPayloads.INSTANCE.playerJoin(
                player.getName().getString(),
                player.getUuidAsString(),
                safeIp(player),
                worldName(player),
                pos.x, pos.y, pos.z,
                player.hasPermissionLevel(2),
                pingOf(player)
            ));
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, srv) -> {
            ServerPlayerEntity player = handler.player;
            chatGuard.clear(player.getUuid());
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.PLAYER_QUIT, AgentEventPayloads.INSTANCE.playerQuit(
                    player.getName().getString(), player.getUuidAsString()));
            }
        });

        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            Entity attackerEntity = source.getAttacker();
            if (!(attackerEntity instanceof ServerPlayerEntity attacker)) return true;
            if (entity == attacker) return true;
            double distance = attacker.getPos().distanceTo(entity.getPos());
            if (AgentEventPayloads.INSTANCE.isReach(distance)) {
                sendAlert("SECURITY_REACH",
                    "即时拦截：玩家 " + attacker.getName().getString() + " 攻击距离 "
                        + String.format(Locale.ROOT, "%.2f", distance) + " 方块",
                    0.95, attacker.getName().getString());
                return false;
            }
            return true;
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, taken, blocked) -> {
            if (entity instanceof ServerPlayerEntity player) {
                double fall = player.fallDistance;
                String cause = source.getName();
                if (cause.toLowerCase(Locale.ROOT).contains("fall")) {
                    AgentClient c = client;
                    if (c != null) {
                        c.sendEvent(AgentEvents.PLAYER_DAMAGE, AgentEventPayloads.INSTANCE.playerDamage(
                            player.getName().getString(), cause, taken, fall));
                        if (AgentEventPayloads.INSTANCE.isNoFall(fall, taken)) {
                            sendAlert("SECURITY_NOFALL",
                                "玩家 " + player.getName().getString() + " 坠落 "
                                    + String.format(Locale.ROOT, "%.1f", fall) + " 方块但伤害仅 "
                                    + String.format(Locale.ROOT, "%.1f", taken),
                                0.85, player.getName().getString());
                        }
                    }
                    return;
                }
            }
            Entity attackerEntity = source.getAttacker();
            if (attackerEntity instanceof ServerPlayerEntity attacker) {
                Vec3d aPos = attacker.getPos();
                Vec3d vPos = entity.getPos();
                double distance = aPos.distanceTo(vPos);
                double angle = Math.toDegrees(Math.atan2(vPos.z - aPos.z, vPos.x - aPos.x));
                double cps = attackTracker.record(attacker.getUuid());
                String victimName = entity.getName().getString();
                String victimType = entityType(entity);
                String victimUuid = entity instanceof ServerPlayerEntity p ? p.getUuidAsString() : "";
                AgentClient c = client;
                if (c != null) {
                    c.sendEvent(AgentEvents.COMBAT_ATTACK, AgentEventPayloads.INSTANCE.combatAttack(
                        attacker.getName().getString(), attacker.getUuidAsString(), victimName, victimType,
                        victimUuid, distance, angle, taken, cps));
                }
                if (AgentEventPayloads.INSTANCE.isAutoClicker(cps)) {
                    sendAlert("SECURITY_AUTO_CLICKER",
                        "Agent 检测：玩家 " + attacker.getName().getString() + " CPS ≈ "
                            + String.format(Locale.ROOT, "%.0f", cps),
                        0.75, attacker.getName().getString());
                }
            }
        });

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            Entity killerEntity = source.getAttacker();
            if (!(killerEntity instanceof ServerPlayerEntity killer)) return;
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.COMBAT_DEATH, AgentEventPayloads.INSTANCE.combatDeath(
                    killer.getName().getString(), entity.getName().getString(), entityType(entity)));
            }
        });

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            String content = message.getContent().getString();
            ChatDecision decision = chatGuard.inspect(sender.getUuid(), content);
            if (decision != ChatDecision.ALLOW) {
                String name = sender.getName().getString();
                switch (decision) {
                    case IP_ADVERTISEMENT -> sendAlert("CHAT_ADVERTISEMENT", "即时拦截：玩家 " + name + " 发送疑似IP地址", 0.9, name);
                    case PHISHING -> sendAlert("CHAT_PHISHING", "即时拦截：玩家 " + name + " 发送外部链接", 0.85, name);
                    case FLOOD -> sendAlert("CHAT_FLOOD", "即时拦截：玩家 " + name + " 聊天刷屏", 0.8, name);
                    default -> {}
                }
                return false;
            }
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.PLAYER_CHAT, AgentEventPayloads.INSTANCE.playerChat(
                    sender.getName().getString(), sender.getUuidAsString(), content));
            }
            return true;
        });

        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.BLOCK_BREAK, AgentEventPayloads.INSTANCE.blockChange(
                    player.getName().getString(), Registries.BLOCK.getId(state.getBlock()).toString(),
                    pos.getX(), pos.getY(), pos.getZ(), world.getRegistryKey().getValue().toString()));
            }
        });

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClient && hand == Hand.MAIN_HAND && player instanceof ServerPlayerEntity sp) {
                BlockPos pos = hitResult.getBlockPos();
                int x = pos.getX(), y = pos.getY(), z = pos.getZ();
                // 仅在主手方块使用事件中上报放置目标（与 Bukkit BlockPlaceEvent 近似）
                String held = Registries.ITEM.getId(sp.getMainHandStack().getItem()).toString();
                if (!held.equals("minecraft:air")) {
                    AgentClient c = client;
                    if (c != null && sp.getMainHandStack().getCount() > 0) {
                        // 放置结果由下面的交互 Mixin 精确上报，避免把普通右键误判为放置
                    }
                }
            }
            return ActionResult.PASS;
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof ItemEntity) return;
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.ENTITY_SPAWN, AgentEventPayloads.INSTANCE.entitySpawn(
                    entityType(entity), world.getRegistryKey().getValue().toString()));
            }
        });

        ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.CHUNK_LOAD, AgentEventPayloads.INSTANCE.chunkLoad(
                    world.getRegistryKey().getValue().toString(), chunk.getPos().x, chunk.getPos().z, false));
            }
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((world, chunk) -> {
            AgentClient c = client;
            if (c != null) {
                c.sendEvent(AgentEvents.CHUNK_UNLOAD, AgentEventPayloads.INSTANCE.chunkUnload(
                    world.getRegistryKey().getValue().toString(), chunk.getPos().x, chunk.getPos().z));
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(srv -> {
            tickCounter++;
            if (tickCounter >= 300) {
                tickCounter = 0;
                AgentClient c = client;
                if (c != null && c.isAuthenticated()) {
                    try {
                        c.sendMetrics(collectMetrics(srv));
                    } catch (Throwable error) {
                        LOGGER.warn("发送指标失败: {}", error.getMessage());
                    }
                }
            }
        });

        CommandRegistrationCallback.EVENT.register(FabricCommandRegistrar::register);
    }

    private synchronized void start(MinecraftServer srv) {
        this.server = srv;
        this.startedAtMillis = System.currentTimeMillis();
        try {
            startClientIfNeeded(srv);
        } catch (Throwable error) {
            LOGGER.error("启动 Aluer Fabric Agent 失败: {}", error.getMessage(), error);
        }
    }

    private synchronized void startClientIfNeeded(MinecraftServer srv) {
        if (client != null || srv == null) return;
        this.server = srv;
        Path configPath = FabricLoader.getInstance().getConfigDir().resolve(AgentJsonConfig.FILE_NAME);
        AgentConfig config = AgentJsonConfig.INSTANCE.loadOrCreate(configPath);
        this.backend = new FabricCommandBackend(srv, LOGGER);
        this.dispatcher = new AgentCommandDispatcher(backend);
        AgentClient created = AgentClients.create(
            config,
            (command, requestId) -> runOnServerThread(srv, command, requestId),
            () -> new AgentRuntimeInfo("7.0.0", srv.getVersion(), "Fabric", srv.getServerPort()),
            () -> {
                double tps = sampleTps(srv);
                return new AgentHeartbeatMetrics(tps, srv.getPlayerManager().getCurrentPlayerCount());
            },
            updated -> AgentJsonConfig.INSTANCE.write(configPath, updated)
        );
        this.client = created;
        created.connect();
        LOGGER.info("Aluer Fabric Agent 已启动: agentId={} engine={} tpsMode=fabric",
            config.getAgentId(), config.getServerUrl());
    }

    private synchronized void stop() {
        AgentClient c = client;
        client = null;
        if (c != null) {
            c.disconnect();
        }
        LOGGER.info("Aluer Fabric Agent 已停止");
    }

    private AgentCommandResultPayload runOnServerThread(
        MinecraftServer srv, AgentCommandPayload command, String requestId
    ) {
        AgentCommandDispatcher d = this.dispatcher;
        if (d == null) {
            return new AgentCommandResultPayload(command.getCommand(), false, "Agent dispatcher 未就绪", System.currentTimeMillis());
        }
        if (srv.isOnThread()) {
            return d.handle(command);
        }
        try {
            CompletableFuture<AgentCommandResultPayload> future = srv.submit(() -> d.handle(command));
            return future.get(10, TimeUnit.SECONDS);
        } catch (Throwable error) {
            LOGGER.warn("[命令执行] 主线程执行命令 {} 失败: {}", command.getCommand(), error.getMessage());
            return new AgentCommandResultPayload(
                command.getCommand(), false, "Server thread execution failed: " + error.getMessage(), System.currentTimeMillis()
            );
        }
    }

    public AgentConfig reloadConfigFromDisk() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve(AgentJsonConfig.FILE_NAME);
        AgentConfig updated = AgentJsonConfig.INSTANCE.loadOrCreate(path);
        AgentClient current = client;
        if (current != null) current.reconfigure(updated);
        return updated;
    }

    public AgentClient getClient() {
        return client;
    }

    public AgentCommandDispatcher getDispatcher() {
        return dispatcher;
    }

    public void sendAlert(String type, String message, double confidence, String source) {
        AgentClient c = client;
        if (c != null) c.sendAlert(type, message, confidence, source);
    }

    // ─── Mixin 回调 ────────────────────────────────

    public boolean handlePlayerMove(ServerPlayerEntity player, PlayerMoveC2SPacket packet, boolean cancelled) {
        if (cancelled || !packet.changesPosition()) return cancelled;
        Vec3d from = player.getPos();
        Vec3d to = new Vec3d(
            packet.getX(player.getX()), packet.getY(player.getY()), packet.getZ(player.getZ()));
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        boolean flying = player.getAbilities().flying;
        GameMode gameMode = player.interactionManager.getGameMode();
        boolean inVehicle = player.hasVehicle();
        if (horizontal > AgentEventPayloads.MAX_INSTANT_SPEED &&
            gameMode == GameMode.SURVIVAL && !player.isFallFlying() && !inVehicle) {
            sendAlert("SECURITY_SPEED",
                "即时拦截：玩家 " + player.getName().getString() + " 水平速度 "
                    + String.format(Locale.ROOT, "%.3f", horizontal) + " blocks/tick",
                0.95, player.getName().getString());
            return true;
        }
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_MOVE, AgentEventPayloads.INSTANCE.playerMove(
                player.getName().getString(), player.getUuidAsString(),
                from.x, from.y, from.z, to.x, to.y, to.z,
                dx, dy, dz, horizontal,
                packet.getYaw(player.getYaw()), packet.getPitch(player.getPitch()),
                flying, player.isFallFlying(), player.isSprinting(), player.isSneaking(),
                player.isTouchingWater(), packet.isOnGround(), gameMode.getName(), inVehicle));
        }
        return false;
    }

    public void handleInventoryClick(ServerPlayerEntity player, ClickSlotC2SPacket packet) {
        AgentClient c = client;
        if (c == null) return;
        ItemStack current = packet.getStack() == null ? ItemStack.EMPTY : packet.getStack();
        ItemStack cursor = player.currentScreenHandler.getCursorStack();
        String currentItem = current.isEmpty() ? "AIR" : Registries.ITEM.getId(current.getItem()).toString();
        String cursorItem = cursor.isEmpty() ? "AIR" : Registries.ITEM.getId(cursor.getItem()).toString();
        String type = String.valueOf(player.currentScreenHandler.getType());
        if (packet.getActionType().name().contains("QUICK_CRAFT")) {
            int slotsCount = packet.getModifiedStacks() == null ? 0 : packet.getModifiedStacks().size();
            c.sendEvent(AgentEvents.INVENTORY_DRAG, AgentEventPayloads.INSTANCE.inventoryDrag(
                player.getName().getString(), Math.max(1, slotsCount)));
        } else {
            c.sendEvent(AgentEvents.INVENTORY_CLICK, AgentEventPayloads.INSTANCE.inventoryClick(
                player.getName().getString(), type, packet.getActionType().name(),
                packet.getSlot(), currentItem, cursorItem));
        }
    }

    public boolean handleSignUpdate(ServerPlayerEntity player, UpdateSignC2SPacket packet) {
        String[] lines = packet.getText();
        for (String line : lines) {
            if (AgentEventPayloads.INSTANCE.isSignLineTooLong(line)) {
                sendAlert("SECURITY_SIGN_EXPLOIT",
                    "即时拦截：玩家 " + player.getName().getString() + " 告示牌文本异常长",
                    0.9, player.getName().getString());
                return true;
            }
        }
        return false;
    }

    public boolean handlePlayerCommand(ServerPlayerEntity player, String rawCommand) {
        if (AgentEventPayloads.INSTANCE.isBlockedCommand(rawCommand)) {
            sendAlert("COMMAND_ABUSE", "即时拦截：玩家 " + player.getName().getString() + " 命令注入尝试",
                0.95, player.getName().getString());
            return true;
        }
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_COMMAND, AgentEventPayloads.INSTANCE.playerCommand(
                player.getName().getString(), rawCommand, player.hasPermissionLevel(2)));
        }
        return false;
    }

    public void handleBlockPlace(ServerPlayerEntity player, BlockHitResult hit, ActionResult result) {
        if (result != ActionResult.SUCCESS) return;
        if (!(player.getMainHandStack().getItem() instanceof BlockItem)) return;
        BlockPos pos = hit.getBlockPos().offset(hit.getSide());
        if (player.getWorld().getBlockState(pos).isAir()) return;
        String material = Registries.ITEM.getId(player.getMainHandStack().getItem()).toString();
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.BLOCK_PLACE, AgentEventPayloads.INSTANCE.blockChange(
                player.getName().getString(), material,
                pos.getX(), pos.getY(), pos.getZ(), worldName(player)));
        }
    }

    public void handleTeleport(ServerPlayerEntity player, double x, double y, double z) {
        Vec3d from = player.getPos();
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_TELEPORT, AgentEventPayloads.INSTANCE.playerTeleport(
                player.getName().getString(), from.x, from.y, from.z, x, y, z, "UNKNOWN"));
        }
    }

    public void handleFishing(ServerPlayerEntity player, String state) {
        AgentClient c = client;
        if (c != null) {
            c.sendEvent(AgentEvents.PLAYER_FISH, AgentEventPayloads.INSTANCE.playerFish(
                player.getName().getString(), state));
        }
    }

    public void handlePickup(ServerPlayerEntity player, ItemStack stack) {
        AgentClient c = client;
        if (c != null && stack != null && !stack.isEmpty()) {
            c.sendEvent(AgentEvents.ENTITY_PICKUP, AgentEventPayloads.INSTANCE.entityPickup(
                player.getName().getString(), Registries.ITEM.getId(stack.getItem()).toString()));
        }
    }

    public double sampleTps(MinecraftServer srv) {
        try {
            float avg = srv.getAverageTickTime();
            if (avg <= 0f) return 20.0;
            double tps = 1000.0 / avg;
            return Math.max(0.0, Math.min(20.0, tps));
        } catch (Throwable ignored) {
            return 20.0;
        }
    }

    private AgentMetricsPayload collectMetrics(MinecraftServer srv) {
        double tps = sampleTps(srv);
        int online = srv.getPlayerManager().getCurrentPlayerCount();
        double tickTime = tps > 0.0 ? 50.0 / tps : 50.0;
        long uptime = Math.max(0L, (System.currentTimeMillis() - startedAtMillis) / 1000L);
        return new AgentMetricsPayload(tps, online, online, null, tickTime, "fabric", uptime);
    }

    private static String safeIp(ServerPlayerEntity player) {
        try {
            String ip = player.getIp();
            return ip == null || ip.isBlank() ? "unknown" : ip;
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static int pingOf(ServerPlayerEntity player) {
        try {
            var method = player.networkHandler.getClass().getMethod("getLatency");
            Object value = method.invoke(player.networkHandler);
            if (value instanceof Number n) return n.intValue();
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static String worldName(ServerPlayerEntity player) {
        return player.getServerWorld().getRegistryKey().getValue().toString();
    }

    private static String entityType(Entity entity) {
        return Registries.ENTITY_TYPE.getId(entity.getType()).toString();
    }
}
