package com.aluer.agent.neoforge;

import com.aluer.agent.plugin.common.AgentCommandDispatcher;
import com.aluer.protocol.agent.AgentCommandPayload;
import com.aluer.protocol.agent.AgentCommands;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import kotlinx.serialization.json.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.Map;

/** NeoForge 游戏内 /aluer 系列命令注册（权限、扫描信息与 Tab 补全与 Bukkit 对齐）。 */
final class NeoForgeCommandRegistrar {
    private NeoForgeCommandRegistrar() {}

    private static final SuggestionProvider<CommandSourceStack> PLAYER_SUGGESTIONS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(
            ctx.getSource().getServer().getPlayerList().getPlayers().stream().map(ServerPlayer::getScoreboardName),
            builder
        );

    private static final SuggestionProvider<CommandSourceStack> TYPE_SUGGESTIONS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(new String[]{"player", "ip"}, builder);

    private static final SuggestionProvider<CommandSourceStack> MODE_SUGGESTIONS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(new String[]{"on", "off", "status"}, builder);

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("aluer").requires(NeoForgeCommandRegistrar::isOp)
            .executes(ctx -> help(ctx.getSource()))
            .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
            .then(Commands.literal("info").executes(ctx -> status(ctx.getSource())))
            .then(Commands.literal("defense").executes(ctx -> defense(ctx.getSource())))
            .then(Commands.literal("reload").executes(ctx -> reload(ctx.getSource())))
            .then(Commands.literal("scan")
                .then(Commands.argument("player", StringArgumentType.word()).suggests(PLAYER_SUGGESTIONS)
                    .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))))
            .then(Commands.literal("players").executes(ctx -> players(ctx.getSource()))));
        dispatcher.register(Commands.literal("aluerstatus").requires(NeoForgeCommandRegistrar::isOp)
            .executes(ctx -> status(ctx.getSource())));
        dispatcher.register(Commands.literal("aluerplayers").requires(NeoForgeCommandRegistrar::isOp)
            .executes(ctx -> players(ctx.getSource())));
        dispatcher.register(Commands.literal("aluerscan").requires(NeoForgeCommandRegistrar::isOp)
            .then(Commands.argument("player", StringArgumentType.word()).suggests(PLAYER_SUGGESTIONS)
                .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))));
        dispatcher.register(Commands.literal("aluerblock").requires(NeoForgeCommandRegistrar::isOp)
            .then(Commands.argument("type", StringArgumentType.word()).suggests(TYPE_SUGGESTIONS)
                .then(Commands.argument("target", StringArgumentType.word())
                    .then(Commands.argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> block(ctx.getSource(),
                            StringArgumentType.getString(ctx, "type"),
                            StringArgumentType.getString(ctx, "target"),
                            StringArgumentType.getString(ctx, "reason"))))
                    .executes(ctx -> block(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"), "管理员手动封禁")))));
        dispatcher.register(Commands.literal("aluerunblock").requires(NeoForgeCommandRegistrar::isOp)
            .then(Commands.argument("type", StringArgumentType.word()).suggests(TYPE_SUGGESTIONS)
                .then(Commands.argument("target", StringArgumentType.word())
                    .executes(ctx -> unblock(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"))))));
        dispatcher.register(Commands.literal("aluerwhitelist").requires(NeoForgeCommandRegistrar::isOp)
            .executes(ctx -> whitelist(ctx.getSource(), "status"))
            .then(Commands.argument("mode", StringArgumentType.word()).suggests(MODE_SUGGESTIONS)
                .executes(ctx -> whitelist(ctx.getSource(), StringArgumentType.getString(ctx, "mode")))));
    }

    private static boolean isOp(CommandSourceStack source) {
        return source.hasPermission(2);
    }

    private static int help(CommandSourceStack source) {
        feedback(source, "[Aluer] /aluer status|info|defense|reload|scan <玩家>|players");
        feedback(source, "[Aluer] /aluerblock <player|ip> <目标> [理由] · /aluerunblock <player|ip> <目标>");
        feedback(source, "[Aluer] /aluerwhitelist <on|off|status>");
        return 1;
    }

    private static int status(CommandSourceStack source) {
        boolean connected = NeoForgeAgentRuntime.getInstance().getClient() != null
            && NeoForgeAgentRuntime.getInstance().getClient().isAuthenticated();
        feedback(source, "[Aluer] Agent v7.1.0 · 引擎: " + (connected ? "已连接" : "未连接"));
        feedback(source, "[Aluer] 在线玩家: " + source.getServer().getPlayerCount()
            + " · TPS: " + String.format(Locale.ROOT, "%.1f", NeoForgeAgentRuntime.getInstance().sampleTps(source.getServer())));
        return 1;
    }

    private static int defense(CommandSourceStack source) {
        boolean connected = NeoForgeAgentRuntime.getInstance().getClient() != null
            && NeoForgeAgentRuntime.getInstance().getClient().isAuthenticated();
        feedback(source, "[Aluer] 防御状态 · Agent: " + (connected ? "已连接" : "未连接")
            + " · 白名单: " + (source.getServer().getPlayerList().isUsingWhitelist() ? "启用" : "关闭"));
        feedback(source, "[Aluer] 在线 " + source.getServer().getPlayerCount()
            + " · TPS " + String.format(Locale.ROOT, "%.1f", NeoForgeAgentRuntime.getInstance().sampleTps(source.getServer()))
            + " · 监听 8 类事件 · 聊天/命令/告示牌/速度/攻击距离即时拦截");
        return 1;
    }

    private static int reload(CommandSourceStack source) {
        try {
            var updated = NeoForgeAgentRuntime.getInstance().reloadConfigFromDisk();
            feedback(source, "[Aluer] 配置已重新加载 · 引擎: " + updated.getServerUrl()
                + " · Agent ID: " + updated.getAgentId());
            return 1;
        } catch (Throwable error) {
            source.sendFailure(Component.literal("[Aluer] 重新加载失败: " + error.getMessage()));
            return 0;
        }
    }

    private static int players(CommandSourceStack source) {
        for (ServerPlayer player : source.getServer().getPlayerList().getPlayers()) {
            feedback(source, "[Aluer] " + player.getScoreboardName()
                + " | IP: " + player.getIpAddress()
                + " | Ping: " + player.connection.latency() + "ms"
                + " | OP: " + player.hasPermissions(2));
        }
        return 1;
    }

    private static int scan(CommandSourceStack source, String target) {
        ServerPlayer player = source.getServer().getPlayerList().getPlayerByName(target);
        if (player == null) {
            source.sendFailure(Component.literal("[Aluer] 玩家不在线: " + target));
            return 0;
        }
        Vec3 pos = player.position();
        feedback(source, "[Aluer] ═══ 扫描: " + player.getScoreboardName() + " ═══");
        feedback(source, "[Aluer] 位置: " + String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", pos.x, pos.y, pos.z));
        feedback(source, "[Aluer] IP: " + player.getIpAddress()
            + " | Ping: " + player.connection.latency() + "ms");
        feedback(source, "[Aluer] 生命: " + String.format(Locale.ROOT, "%.1f/%.1f", player.getHealth(), player.getMaxHealth())
            + " | 模式: " + player.gameMode.getGameModeForPlayer().getName()
            + " | OP: " + player.hasPermissions(2));
        feedback(source, "[Aluer] 飞行: " + player.getAbilities().flying
            + " | 滑翔: " + player.isFallFlying()
            + " | 载具: " + player.isPassenger());
        return 1;
    }

    private static int block(CommandSourceStack source, String type, String target, String reason) {
        AgentCommandDispatcher d = NeoForgeAgentRuntime.getInstance().getDispatcher();
        if (d == null) return 0;
        boolean ok = type.equalsIgnoreCase("ip") ? d.banIP(target, reason) : d.banPlayer(target, reason);
        feedback(source, "[Aluer] " + (ok ? "已封禁 " : "封禁失败 ") + type + ": " + target);
        return ok ? 1 : 0;
    }

    private static int unblock(CommandSourceStack source, String type, String target) {
        AgentCommandDispatcher d = NeoForgeAgentRuntime.getInstance().getDispatcher();
        if (d == null) return 0;
        boolean ok = type.equalsIgnoreCase("ip") ? d.unbanIP(target) : d.unbanPlayer(target);
        feedback(source, "[Aluer] " + (ok ? "已解封 " : "解封失败 ") + type + ": " + target);
        return ok ? 1 : 0;
    }

    private static int whitelist(CommandSourceStack source, String mode) {
        AgentCommandDispatcher d = NeoForgeAgentRuntime.getInstance().getDispatcher();
        if (d == null) return 0;
        if (mode.equalsIgnoreCase("on") || mode.equalsIgnoreCase("enable")) {
            d.handle(new AgentCommandPayload(AgentCommands.ENABLE_WHITELIST, "", "", new JsonObject(Map.of())));
            feedback(source, "[Aluer] 白名单已启用");
            return 1;
        }
        if (mode.equalsIgnoreCase("off") || mode.equalsIgnoreCase("disable")) {
            d.handle(new AgentCommandPayload(AgentCommands.DISABLE_WHITELIST, "", "", new JsonObject(Map.of())));
            feedback(source, "[Aluer] 白名单已关闭");
            return 1;
        }
        feedback(source, "[Aluer] 白名单状态: " + (source.getServer().getPlayerList().isUsingWhitelist() ? "启用" : "关闭"));
        return 1;
    }

    private static void feedback(CommandSourceStack source, String message) {
        source.sendSuccess(() -> Component.literal(message), false);
    }
}
