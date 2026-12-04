package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock;
import com.simibubi.create.AllItems;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class FoldingMagazineWrenchMixin {
    // A held attack key would otherwise send another START packet every tick after cancellation.
    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void createFireControl$preventHeldWrenchMining(boolean attacking, CallbackInfo callback) {
        Minecraft client = (Minecraft) (Object) this;
        if (attacking && client.player != null && client.gameMode != null
                && AllItems.WRENCH.isIn(client.player.getMainHandItem())
                && client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && FoldingMagazineBlock.isMagazine(client.player.level().getBlockState(hit.getBlockPos()))) {
            client.gameMode.stopDestroyBlock();
            callback.cancel();
        }
    }
}
