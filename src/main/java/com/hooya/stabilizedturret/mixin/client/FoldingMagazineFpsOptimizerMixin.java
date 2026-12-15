package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The optimizer tests only the anchor. Let the renderer check the displaced hatch and camera together. */
@Pseudo
@Mixin(targets = "dev.noxora.createfpsoptimizer.OptimizationController", remap = false)
public abstract class FoldingMagazineFpsOptimizerMixin {
    @Inject(method = "shouldRender(Lnet/minecraft/world/level/block/entity/BlockEntity;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void createFireControl$checkMagazineBounds(BlockEntity entity, CallbackInfoReturnable<Boolean> cir) {
        if (entity instanceof FoldingMagazineBlockEntity) cir.setReturnValue(true);
    }
}
