package com.aluer.agent.fabric.mixin;

import com.aluer.agent.fabric.FabricAgentRuntime;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在玩家拾取物品后上报 ENTITY_PICKUP（Fabric API 未提供拾取事件）。 */
@Mixin(ItemEntity.class)
public abstract class ItemEntityMixin {
    @Unique
    private ItemStack aluer$beforePickup;

    @Inject(method = "onPlayerCollision", at = @At("HEAD"))
    private void aluer$beforeCollision(PlayerEntity player, CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        aluer$beforePickup = self.getStack().copy();
    }

    @Inject(method = "onPlayerCollision", at = @At("TAIL"))
    private void aluer$afterCollision(PlayerEntity player, CallbackInfo ci) {
        if (!(player instanceof ServerPlayerEntity serverPlayer)) return;
        ItemEntity self = (ItemEntity) (Object) this;
        int before = aluer$beforePickup == null ? 0 : aluer$beforePickup.getCount();
        int after = self.getStack().getCount();
        if (self.isRemoved() || after < before) {
            FabricAgentRuntime.getInstance().handlePickup(serverPlayer, aluer$beforePickup);
        }
    }
}
