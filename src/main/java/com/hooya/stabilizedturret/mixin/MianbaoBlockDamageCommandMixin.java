package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.config.FireControlSettings;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.LevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Keeps the native admin command and the Fire Control editor on the same setting. */
@Pseudo
@Mixin(targets = "net.mcreator.myfirstmod.procedures.ExplosionblastcommandlogicProcedure", remap = false)
public abstract class MianbaoBlockDamageCommandMixin {
    @WrapOperation(method = "execute", at = @At(value = "INVOKE", target =
            "Lnet/mcreator/myfirstmod/api/WeaponBlockDamageApi;setEnabled(Lnet/minecraft/world/level/LevelAccessor;Z)V"),
            require = 0)
    private static void fireControl$saveBlockDamage(LevelAccessor level, boolean enabled, Operation<Void> original) {
        if (level.isClientSide() || level.getServer() == null || !FireControlSettings.setWeaponBlockDamage(enabled)) {
            original.call(level, enabled);
        }
    }
}
