package com.aluer.agent.fabric.mixin;

import com.aluer.agent.fabric.FabricAgentRuntime;
import net.minecraft.entity.projectile.FishingBobberEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 收竿时上报 PLAYER_FISH（仅在钓到鱼或实体时）。 */
@Mixin(FishingBobberEntity.class)
public abstract class FishingBobberEntityMixin {
    @Shadow
    private boolean caughtFish;

    @Inject(method = "use", at = @At("HEAD"))
    private void aluer$onUse(ItemStack stack, CallbackInfoReturnable<Integer> cir) {
        FishingBobberEntity self = (FishingBobberEntity) (Object) this;
        if (!(self.getPlayerOwner() instanceof ServerPlayerEntity player)) return;
        if (self.getHookedEntity() != null) {
            FabricAgentRuntime.getInstance().handleFishing(player, "CAUGHT_ENTITY");
        } else if (caughtFish) {
            FabricAgentRuntime.getInstance().handleFishing(player, "CAUGHT_FISH");
        }
    }
}
