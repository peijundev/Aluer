package com.aluer.agent.fabric.mixin;

import com.aluer.agent.fabric.FabricAgentRuntime;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.network.packet.c2s.play.ChatCommandSignedC2SPacket;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CommandExecutionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 补齐 Fabric API 未覆盖的玩家移动/物品栏/告示牌/命令预处理事件，并执行即时拦截。 */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class ServerPlayNetworkHandlerMixin {
    @Inject(method = "onPlayerMove", at = @At("HEAD"), cancellable = true)
    private void aluer$onPlayerMove(PlayerMoveC2SPacket packet, CallbackInfo ci) {
        ServerPlayNetworkHandler self = (ServerPlayNetworkHandler) (Object) this;
        if (self.player == null) return;
        if (FabricAgentRuntime.getInstance().handlePlayerMove(self.player, packet, false)) {
            ci.cancel();
        }
    }

    @Inject(method = "requestTeleport(DDDFF)V", at = @At("HEAD"))
    private void aluer$requestTeleport(double x, double y, double z, float yaw, float pitch, CallbackInfo ci) {
        ServerPlayNetworkHandler self = (ServerPlayNetworkHandler) (Object) this;
        if (self.player != null) {
            FabricAgentRuntime.getInstance().handleTeleport(self.player, x, y, z);
        }
    }

    @Inject(method = "onClickSlot", at = @At("HEAD"))
    private void aluer$onClickSlot(ClickSlotC2SPacket packet, CallbackInfo ci) {
        ServerPlayNetworkHandler self = (ServerPlayNetworkHandler) (Object) this;
        if (self.player != null) {
            FabricAgentRuntime.getInstance().handleInventoryClick(self.player, packet);
        }
    }

    @Inject(method = "onUpdateSign", at = @At("HEAD"), cancellable = true)
    private void aluer$onUpdateSign(UpdateSignC2SPacket packet, CallbackInfo ci) {
        ServerPlayNetworkHandler self = (ServerPlayNetworkHandler) (Object) this;
        if (self.player != null && FabricAgentRuntime.getInstance().handleSignUpdate(self.player, packet)) {
            ci.cancel();
        }
    }

    @Inject(method = "onCommandExecution", at = @At("HEAD"), cancellable = true)
    private void aluer$onCommandExecution(CommandExecutionC2SPacket packet, CallbackInfo ci) {
        ServerPlayNetworkHandler self = (ServerPlayNetworkHandler) (Object) this;
        if (self.player != null && FabricAgentRuntime.getInstance().handlePlayerCommand(self.player, packet.command())) {
            ci.cancel();
        }
    }

    @Inject(method = "onChatCommandSigned", at = @At("HEAD"), cancellable = true)
    private void aluer$onChatCommandSigned(ChatCommandSignedC2SPacket packet, CallbackInfo ci) {
        ServerPlayNetworkHandler self = (ServerPlayNetworkHandler) (Object) this;
        if (self.player != null && FabricAgentRuntime.getInstance().handlePlayerCommand(self.player, packet.command())) {
            ci.cancel();
        }
    }
}
