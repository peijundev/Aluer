package com.aluer.agent.fabric;

import com.aluer.agent.plugin.common.AgentCommandDispatcher;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.command.CommandRegistryAccess;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.Locale;

/** Fabric 游戏内 /aluer 系列命令注册。 */
final class FabricCommandRegistrar {
    private FabricCommandRegistrar() {}

    static void register(CommandDispatcher<ServerCommandSource> dispatcher,
                         CommandRegistryAccess registryAccess,
                         CommandManager.RegistrationEnvironment environment) {
        dispatcher.register(CommandManager.literal("aluer")
            .executes(ctx -> help(ctx.getSource()))
            .then(CommandManager.literal("status").executes(ctx -> status(ctx.getSource())))
            .then(CommandManager.literal("info").executes(ctx -> status(ctx.getSource())))
            .then(CommandManager.literal("scan")
                .then(CommandManager.argument("player", StringArgumentType.word())
                    .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))))
            .then(CommandManager.literal("players").executes(ctx -> players(ctx.getSource()))));
        dispatcher.register(CommandManager.literal("aluerstatus").executes(ctx -> status(ctx.getSource())));
        dispatcher.register(CommandManager.literal("aluerplayers").executes(ctx -> players(ctx.getSource())));
        dispatcher.register(CommandManager.literal("aluerscan")
            .then(CommandManager.argument("player", StringArgumentType.word())
                .executes(ctx -> scan(ctx.getSource(), StringArgumentType.getString(ctx, "player")))));
        dispatcher.register(CommandManager.literal("aluerblock")
            .then(CommandManager.argument("type", StringArgumentType.word())
                .then(CommandManager.argument("target", StringArgumentType.word())
                    .then(CommandManager.argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> block(ctx.getSource(),
                            StringArgumentType.getString(ctx, "type"),
                            StringArgumentType.getString(ctx, "target"),
                            StringArgumentType.getString(ctx, "reason"))))
                    .executes(ctx -> block(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"), "管理员手动封禁")))));
        dispatcher.register(CommandManager.literal("aluerunblock")
            .then(CommandManager.argument("type", StringArgumentType.word())
                .then(CommandManager.argument("target", StringArgumentType.word())
                    .executes(ctx -> unblock(ctx.getSource(),
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "target"))))));
        dispatcher.register(CommandManager.literal("aluerwhitelist")
            .executes(ctx -> whitelist(ctx.getSource(), "status"))
            .then(CommandManager.argument("mode", StringArgumentType.word())
                .executes(ctx -> whitelist(ctx.getSource(), StringArgumentType.getString(ctx, "mode")))));
    }

    private static int help(ServerCommandSource source) {
        feedback(source, "[Aluer] /aluer status|info|scan <玩家>|players");
        feedback(source, "[Aluer] /aluerblock <player|ip> <目标> [理由] · /aluerunblock <player|ip> <目标>");
        feedback(source, "[Aluer] /aluerwhitelist <on|off|status>");
        return 1;
    }

    private static int status(ServerCommandSource source) {
        AgentCommandDispatcher d = FabricAgentRuntime.getInstance().getDispatcher();
        boolean connected = FabricAgentRuntime.getInstance().getClient() != null
            && FabricAgentRuntime.getInstance().getClient().isAuthenticated();
        feedback(source, "[Aluer] Agent v6.0.0 · 引擎: " + (connected ? "已连接" : "未连接"));
        feedback(source, "[Aluer] 在线玩家: " + source.getServer().getPlayerManager().getCurrentPlayerCount()
            + " · TPS: " + String.format(Locale.ROOT, "%.1f", FabricAgentRuntime.getInstance().sampleTps(source.getServer())));
        return 1;
    }

    private static int players(ServerCommandSource source) {
        for (ServerPlayerEntity player : source.getServer().getPlayerManager().getPlayerList()) {
            feedback(source, "[Aluer] " + player.getName().getString() + " | IP: " + player.getIp());
        }
        return 1;
    }

    private static int scan(ServerCommandSource source, String target) {
        ServerPlayerEntity player = source.getServer().getPlayerManager().getPlayer(target);
        if (player == null) {
            source.sendError(Text.literal("[Aluer] 玩家不在线: " + target));
            return 0;
        }
        feedback(source, "[Aluer] 已对 " + target + " 执行基础状态采集（在线/连接正常）");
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
            d.handle(new com.aluer.protocol.agent.AgentCommandPayload(
                com.aluer.protocol.agent.AgentCommands.ENABLE_WHITELIST, "", "", new kotlinx.serialization.json.JsonObject(java.util.Map.of())));
            feedback(source, "[Aluer] 白名单已启用");
            return 1;
        }
        if (mode.equalsIgnoreCase("off") || mode.equalsIgnoreCase("disable")) {
            d.handle(new com.aluer.protocol.agent.AgentCommandPayload(
                com.aluer.protocol.agent.AgentCommands.DISABLE_WHITELIST, "", "", new kotlinx.serialization.json.JsonObject(java.util.Map.of())));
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
