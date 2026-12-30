package com.aluer.agent.fabric.mixin;

import com.aluer.agent.fabric.FabricAgentRuntime;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.network.ServerPlayerInteractionManager;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 在服务端方块交互成功后上报 BLOCK_PLACE。 */
@Mixin(ServerPlayerInteractionManager.class)
public abstract class ServerPlayerInteractionManagerMixin {
    @Inject(method = "interactBlock", at = @At("RETURN"))
    private void aluer$afterInteractBlock(
        ServerPlayerEntity player, World world, ItemStack stack, Hand hand, BlockHitResult hitResult,
        CallbackInfoReturnable<ActionResult> cir
    ) {
        if (player != null && hand == Hand.MAIN_HAND) {
            FabricAgentRuntime.getInstance().handleBlockPlace(player, hitResult, cir.getReturnValue());
        }
    }
}
