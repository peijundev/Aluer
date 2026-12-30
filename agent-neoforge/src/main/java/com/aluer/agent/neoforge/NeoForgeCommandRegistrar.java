package com.aluer.agent.neoforge;

import com.aluer.agent.plugin.common.AgentCommandDispatcher;
import com.aluer.protocol.agent.AgentCommandPayload;
import com.aluer.protocol.agent.AgentCommands;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import kotlinx.serialization.json.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;
import java.util.Map;

/** NeoForge 游戏内 /aluer 系列命令注册。 */
final class NeoForgeCommandRegistrar {
    private NeoForgeCommandRegistrar() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("aluer")
            .executes(ctx -> help(ctx.getSource()))
            .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
            .then(Commands.literal("info").executes(ctx -> status(ctx.getSource())))
            .then(Commands.literal("scan")
                .then(Commands.argument("player", StringArgumentType.word())
                    .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))))
            .then(Commands.literal("players").executes(ctx -> players(ctx.getSource()))));
        dispatcher.register(Commands.literal("aluerstatus").executes(ctx -> status(ctx.getSource())));
        dispatcher.register(Commands.literal("aluerplayers").executes(ctx -> players(ctx.getSource())));
        dispatcher.register(Commands.literal("aluerscan")
            .then(Commands.argument("player", StringArgumentType.word())
                .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))));
        dispatcher.register(Commands.literal("aluerblock")
            .then(Commands.argument("type", StringArgumentType.word())
                .then(Commands.argument("target", StringArgumentType.word())
                    .then(Commands.argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> block(ctx.getSource(),
                            StringArgumentType.getString(ctx, "type"),
                            StringArgumentType.getString(ctx, "target"),
                            StringArgumentType.getString(ctx, "reason"))))
                    .executes(ctx -> block(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"), "管理员手动封禁")))));
        dispatcher.register(Commands.literal("aluerunblock")
            .then(Commands.argument("type", StringArgumentType.word())
                .then(Commands.argument("target", StringArgumentType.word())
                    .executes(ctx -> unblock(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"))))));
        dispatcher.register(Commands.literal("aluerwhitelist")
            .executes(ctx -> whitelist(ctx.getSource(), "status"))
            .then(Commands.argument("mode", StringArgumentType.word())
                .executes(ctx -> whitelist(ctx.getSource(), StringArgumentType.getString(ctx, "mode")))));
    }

    private static int help(CommandSourceStack source) {
        feedback(source, "[Aluer] /aluer status|info|scan <玩家>|players");
        feedback(source, "[Aluer] /aluerblock <player|ip> <目标> [理由] · /aluerunblock <player|ip> <目标>");
        feedback(source, "[Aluer] /aluerwhitelist <on|off|status>");
        return 1;
    }

    private static int status(CommandSourceStack source) {
        boolean connected = NeoForgeAgentRuntime.getInstance().getClient() != null
            && NeoForgeAgentRuntime.getInstance().getClient().isAuthenticated();
        feedback(source, "[Aluer] Agent v5.2.0 · 引擎: " + (connected ? "已连接" : "未连接"));
        feedback(source, "[Aluer] 在线玩家: " + source.getServer().getPlayerCount()
            + " · TPS: " + String.format(Locale.ROOT, "%.1f", NeoForgeAgentRuntime.getInstance().sampleTps(source.getServer())));
        return 1;
    }

    private static int players(CommandSourceStack source) {
        for (ServerPlayer player : source.getServer().getPlayerList().getPlayers()) {
            feedback(source, "[Aluer] " + player.getScoreboardName() + " | IP: " + player.getIpAddress());
        }
        return 1;
    }

    private static int scan(CommandSourceStack source, String target) {
        ServerPlayer player = source.getServer().getPlayerList().getPlayerByName(target);
        if (player == null) {
            source.sendFailure(Component.literal("[Aluer] 玩家不在线: " + target));
            return 0;
        }
        feedback(source, "[Aluer] 已对 " + target + " 执行基础状态采集（在线/连接正常）");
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
