package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.controller.CannonMountCompat;
import com.hooya.stabilizedturret.content.controller.ManagedCannonDamage;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import rbasamoyai.createbigcannons.cannon_control.contraption.AbstractMountedCannonContraption;
import rbasamoyai.createbigcannons.cannon_control.contraption.PitchOrientedContraptionEntity;

@Mixin(value = PitchOrientedContraptionEntity.class, remap = false)
public abstract class ManagedCannonLaunchMixin {
    @WrapOperation(method = "tickContraption", at = @At(value = "INVOKE", target =
            "Lrbasamoyai/createbigcannons/cannon_control/contraption/AbstractMountedCannonContraption;tick"
                    + "(Lnet/minecraft/world/level/Level;Lrbasamoyai/createbigcannons/cannon_control/contraption/PitchOrientedContraptionEntity;)V"))
    private void fireControl$markAutomaticRounds(AbstractMountedCannonContraption contraption, Level level,
                                                  PitchOrientedContraptionEntity cannon, Operation<Void> original) {
        if (!level.isClientSide() && cannon.getController() instanceof BlockEntity mount
                && CannonMountCompat.isAutomaticFireActive(mount)) {
            ManagedCannonDamage.runLaunch(() -> original.call(contraption, level, cannon));
        } else {
            original.call(contraption, level, cannon);
        }
    }
}
