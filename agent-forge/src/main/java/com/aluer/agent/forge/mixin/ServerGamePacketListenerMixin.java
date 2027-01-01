package com.aluer.agent.forge.mixin;

import com.aluer.agent.forge.ForgeAgentRuntime;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Forge 端补齐 Forge 事件总线未覆盖的移动/物品栏/告示牌数据包入口。 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @Inject(method = "handleMovePlayer", at = @At("HEAD"), cancellable = true)
    private void aluer$onMove(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        ServerGamePacketListenerImpl self = (ServerGamePacketListenerImpl) (Object) this;
        if (self.player != null && ForgeAgentRuntime.getInstance().handleMovePacket(self.player, packet)) {
            ci.cancel();
        }
    }

    @Inject(method = "handleContainerClick", at = @At("HEAD"))
    private void aluer$onContainerClick(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        ServerGamePacketListenerImpl self = (ServerGamePacketListenerImpl) (Object) this;
        if (self.player != null) {
            ForgeAgentRuntime.getInstance().handleInventoryClick(self.player, packet);
        }
    }

    @Inject(method = "handleSignUpdate", at = @At("HEAD"), cancellable = true)
    private void aluer$onSignUpdate(ServerboundSignUpdatePacket packet, CallbackInfo ci) {
        ServerGamePacketListenerImpl self = (ServerGamePacketListenerImpl) (Object) this;
        if (self.player != null && ForgeAgentRuntime.getInstance().handleSignUpdate(self.player, packet)) {
            ci.cancel();
        }
    }
}
