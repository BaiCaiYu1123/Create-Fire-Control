package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.controller.LandAttackMissileFlight;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Slice;

import static com.hooya.stabilizedturret.mixin.StabilizedTurretMixinPlugin.MIANBAO_CRUISE_SMOKE_OWNER;
import static com.hooya.stabilizedturret.mixin.StabilizedTurretMixinPlugin.MIANBAO_CRUISE_TRAIL_DESCRIPTOR;

/** Extends the legacy cruise plume to the shared visual-only powered phase. */
@Pseudo
@Mixin(targets = {"net.mcreator.myfirstmod.procedures.CruisemissiletrailProcedure",
        "net.mcreator.myfirstmod.procedures.CruisemissilelowtrailProcedure",
        "net.mcreator.myfirstmod.procedures.NuclearcruisemissiletrailProcedure"}, remap = false)
public abstract class MianbaoCruiseExhaustWindowMixin {
    // The smoke call ends the slice before the low-altitude guidance code.
    @ModifyConstant(method = "execute" + MIANBAO_CRUISE_TRAIL_DESCRIPTOR,
            constant = @Constant(doubleValue = 75.0, ordinal = 0),
            slice = @Slice(to = @At(value = "INVOKE", ordinal = 0,
                    target = "L" + MIANBAO_CRUISE_SMOKE_OWNER + ";execute" + MIANBAO_CRUISE_TRAIL_DESCRIPTOR)),
            require = 0)
    private static double createFireControl$exhaustWindow(double value,
            LevelAccessor level, double x, double y, double z, Entity missile) {
        return LandAttackMissileFlight.managed(missile) ? Double.MAX_VALUE : value;
    }
}
