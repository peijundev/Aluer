package com.aluer.agent.fabric;

import com.aluer.agent.plugin.common.AgentCommandDispatcher;
import com.aluer.protocol.agent.AgentCommandPayload;
import com.aluer.protocol.agent.AgentCommands;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.command.CommandRegistryAccess;
import net.minecraft.command.CommandSource;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.util.Locale;

/** Fabric 游戏内 /aluer 系列命令注册（权限、扫描信息与 Tab 补全与 Bukkit 对齐）。 */
final class FabricCommandRegistrar {
    private FabricCommandRegistrar() {}

    private static final SuggestionProvider<ServerCommandSource> PLAYER_SUGGESTIONS = (ctx, builder) ->
        CommandSource.suggestMatching(
            ctx.getSource().getServer().getPlayerManager().getPlayerList().stream()
                .map(p -> p.getName().getString()),
            builder
        );

    private static final SuggestionProvider<ServerCommandSource> TYPE_SUGGESTIONS = (ctx, builder) ->
        CommandSource.suggestMatching(new String[]{"player", "ip"}, builder);

    private static final SuggestionProvider<ServerCommandSource> MODE_SUGGESTIONS = (ctx, builder) ->
        CommandSource.suggestMatching(new String[]{"on", "off", "status"}, builder);

    static void register(CommandDispatcher<ServerCommandSource> dispatcher,
                         CommandRegistryAccess registryAccess,
                         CommandManager.RegistrationEnvironment environment) {
        dispatcher.register(CommandManager.literal("aluer").requires(FabricCommandRegistrar::isOp)
            .executes(ctx -> help(ctx.getSource()))
            .then(CommandManager.literal("status").executes(ctx -> status(ctx.getSource())))
            .then(CommandManager.literal("info").executes(ctx -> status(ctx.getSource())))
            .then(CommandManager.literal("defense").executes(ctx -> defense(ctx.getSource())))
            .then(CommandManager.literal("reload").executes(ctx -> reload(ctx.getSource())))
            .then(CommandManager.literal("scan")
                .then(CommandManager.argument("player", StringArgumentType.word()).suggests(PLAYER_SUGGESTIONS)
                    .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))))
            .then(CommandManager.literal("players").executes(ctx -> players(ctx.getSource()))));
        dispatcher.register(CommandManager.literal("aluerstatus").requires(FabricCommandRegistrar::isOp)
            .executes(ctx -> status(ctx.getSource())));
        dispatcher.register(CommandManager.literal("aluerplayers").requires(FabricCommandRegistrar::isOp)
            .executes(ctx -> players(ctx.getSource())));
        dispatcher.register(CommandManager.literal("aluerscan").requires(FabricCommandRegistrar::isOp)
            .then(CommandManager.argument("player", StringArgumentType.word()).suggests(PLAYER_SUGGESTIONS)
                .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))));
        dispatcher.register(CommandManager.literal("aluerblock").requires(FabricCommandRegistrar::isOp)
            .then(CommandManager.argument("type", StringArgumentType.word()).suggests(TYPE_SUGGESTIONS)
                .then(CommandManager.argument("target", StringArgumentType.word())
                    .then(CommandManager.argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> block(ctx.getSource(),
                            StringArgumentType.getString(ctx, "type"),
                            StringArgumentType.getString(ctx, "target"),
                            StringArgumentType.getString(ctx, "reason"))))
                    .executes(ctx -> block(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"), "管理员手动封禁")))));
        dispatcher.register(CommandManager.literal("aluerunblock").requires(FabricCommandRegistrar::isOp)
            .then(CommandManager.argument("type", StringArgumentType.word()).suggests(TYPE_SUGGESTIONS)
                .then(CommandManager.argument("target", StringArgumentType.word())
                    .executes(ctx -> unblock(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"))))));
        dispatcher.register(CommandManager.literal("aluerwhitelist").requires(FabricCommandRegistrar::isOp)
            .executes(ctx -> whitelist(ctx.getSource(), "status"))
            .then(CommandManager.argument("mode", StringArgumentType.word()).suggests(MODE_SUGGESTIONS)
                .executes(ctx -> whitelist(ctx.getSource(), StringArgumentType.getString(ctx, "mode")))));
    }

    private static boolean isOp(ServerCommandSource source) {
        return source.hasPermissionLevel(2);
    }

    private static int help(ServerCommandSource source) {
        feedback(source, "[Aluer] /aluer status|info|defense|reload|scan <玩家>|players");
        feedback(source, "[Aluer] /aluerblock <player|ip> <目标> [理由] · /aluerunblock <player|ip> <目标>");
        feedback(source, "[Aluer] /aluerwhitelist <on|off|status>");
        return 1;
    }

    private static int status(ServerCommandSource source) {
        AgentCommandDispatcher d = FabricAgentRuntime.getInstance().getDispatcher();
        boolean connected = FabricAgentRuntime.getInstance().getClient() != null
            && FabricAgentRuntime.getInstance().getClient().isAuthenticated();
        feedback(source, "[Aluer] Agent v7.1.0 · 引擎: " + (connected ? "已连接" : "未连接"));
        feedback(source, "[Aluer] 在线玩家: " + source.getServer().getPlayerManager().getCurrentPlayerCount()
            + " · TPS: " + String.format(Locale.ROOT, "%.1f", FabricAgentRuntime.getInstance().sampleTps(source.getServer())));
        return 1;
    }

    private static int defense(ServerCommandSource source) {
        boolean connected = FabricAgentRuntime.getInstance().getClient() != null
            && FabricAgentRuntime.getInstance().getClient().isAuthenticated();
        feedback(source, "[Aluer] 防御状态 · Agent: " + (connected ? "已连接" : "未连接")
            + " · 白名单: " + (source.getServer().getPlayerManager().isWhitelistEnabled() ? "启用" : "关闭"));
        feedback(source, "[Aluer] 在线 " + source.getServer().getPlayerManager().getCurrentPlayerCount()
            + " · TPS " + String.format(Locale.ROOT, "%.1f", FabricAgentRuntime.getInstance().sampleTps(source.getServer()))
            + " · 监听 8 类事件 · 聊天/命令/告示牌/速度/攻击距离即时拦截");
        return 1;
    }

    private static int reload(ServerCommandSource source) {
        try {
            var updated = FabricAgentRuntime.getInstance().reloadConfigFromDisk();
            feedback(source, "[Aluer] 配置已重新加载 · 引擎: " + updated.getServerUrl()
                + " · Agent ID: " + updated.getAgentId());
            return 1;
        } catch (Throwable error) {
            source.sendError(Text.literal("[Aluer] 重新加载失败: " + error.getMessage()));
            return 0;
        }
    }

    private static int pingOf(ServerCommandSource source, ServerPlayerEntity player) {
        return player.networkHandler.getLatency();
    }

    private static int players(ServerCommandSource source) {
        for (ServerPlayerEntity player : source.getServer().getPlayerManager().getPlayerList()) {
            feedback(source, "[Aluer] " + player.getName().getString()
                + " | IP: " + player.getIp()
                + " | Ping: " + pingOf(source, player) + "ms"
                + " | OP: " + player.hasPermissionLevel(2));
        }
        return 1;
    }

    private static int scan(ServerCommandSource source, String target) {
        ServerPlayerEntity player = source.getServer().getPlayerManager().getPlayer(target);
        if (player == null) {
            source.sendError(Text.literal("[Aluer] 玩家不在线: " + target));
            return 0;
        }
        Vec3d pos = player.getPos();
        feedback(source, "[Aluer] ═══ 扫描: " + player.getName().getString() + " ═══");
        feedback(source, "[Aluer] 位置: " + String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", pos.x, pos.y, pos.z));
        feedback(source, "[Aluer] IP: " + player.getIp() + " | Ping: " + pingOf(source, player) + "ms");
        feedback(source, "[Aluer] 生命: " + String.format(Locale.ROOT, "%.1f/%.1f", player.getHealth(), player.getMaxHealth())
            + " | 模式: " + player.interactionManager.getGameMode().getName()
            + " | OP: " + player.hasPermissionLevel(2));
        feedback(source, "[Aluer] 飞行: " + player.getAbilities().flying
            + " | 滑翔: " + player.isFallFlying()
            + " | 载具: " + player.hasVehicle());
        return 1;
    }

    private static int block(ServerCommandSource source, String type, String target, String reason) {
        AgentCommandDispatcher d = FabricAgentRuntime.getInstance().getDispatcher();
        if (d == null) return 0;
        boolean ok = type.equalsIgnoreCase("ip") ? d.banIP(target, reason) : d.banPlayer(target, reason);
        feedback(source, "[Aluer] " + (ok ? "已封禁 " : "封禁失败 ") + type + ": " + target);
        return ok ? 1 : 0;
    }

    private static int unblock(ServerCommandSource source, String type, String target) {
        AgentCommandDispatcher d = FabricAgentRuntime.getInstance().getDispatcher();
        if (d == null) return 0;
        boolean ok = type.equalsIgnoreCase("ip") ? d.unbanIP(target) : d.unbanPlayer(target);
        feedback(source, "[Aluer] " + (ok ? "已解封 " : "解封失败 ") + type + ": " + target);
        return ok ? 1 : 0;
    }

    private static int whitelist(ServerCommandSource source, String mode) {
        AgentCommandDispatcher d = FabricAgentRuntime.getInstance().getDispatcher();
        if (d == null) return 0;
        if (mode.equalsIgnoreCase("on") || mode.equalsIgnoreCase("enable")) {
            d.handle(new AgentCommandPayload(AgentCommands.ENABLE_WHITELIST, "", "", new kotlinx.serialization.json.JsonObject(java.util.Map.of())));
            feedback(source, "[Aluer] 白名单已启用");
            return 1;
        }
        if (mode.equalsIgnoreCase("off") || mode.equalsIgnoreCase("disable")) {
            d.handle(new AgentCommandPayload(AgentCommands.DISABLE_WHITELIST, "", "", new kotlinx.serialization.json.JsonObject(java.util.Map.of())));
            feedback(source, "[Aluer] 白名单已关闭");
            return 1;
        }
        boolean enabled = source.getServer().getPlayerManager().isWhitelistEnabled();
        feedback(source, "[Aluer] 白名单状态: " + (enabled ? "启用" : "关闭"));
        return 1;
    }

    private static void feedback(ServerCommandSource source, String message) {
        source.sendFeedback(() -> Text.literal(message), false);
    }
}
