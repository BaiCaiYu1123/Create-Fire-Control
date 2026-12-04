package com.hooya.stabilizedturret.mixin;

import com.cbc_terminal_ballistics.util.CBCReflect;
import com.hooya.stabilizedturret.content.armor.EquivalentArmor;
import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(targets = "com.cbc_terminal_ballistics.ballistics.TBImpactService", remap = false)
public abstract class PolyArmorTerminalRicochetMixin {
    // The hardness read inside the 2.3.0 bounce calculation uses the surface material.
    @Definition(id = "penalty", local = @Local(type = double.class, name = "hardnessPenaltyRaw"))
    @Expression("penalty")
    @ModifyExpressionValue(method = "calculate", at = @At("MIXINEXTRAS:EXPRESSION"),
            slice = @Slice(
                    from = @At(value = "FIELD", target = "Lcom/cbc_terminal_ballistics/config/TBConfig;AUTOCANNON_ARMOR_DAMAGE_MULTIPLIER:Lnet/neoforged/neoforge/common/ModConfigSpec$DoubleValue;"),
                    to = @At(value = "INVOKE", target = "Lcom/cbc_terminal_ballistics/util/CBCReflect;baseProjectileBounceChance()D")),
            require = 1, allow = 1)
    private static double fireControl$surfaceBounceHardnessPenalty(double penalty, Entity projectile, Object context,
            BlockState state, BlockHitResult hit, boolean autocannon, @Local(name = "penetration") double penetration) {
        var level = projectile.level();
        var pos = hit.getBlockPos();
        if (!EquivalentArmor.activeAt(level, pos)) return penalty;
        return EquivalentArmor.ricochetMaterial(() -> CBCReflect.armorHardness(level, state, pos, 1.0)) - penetration;
    }
}
