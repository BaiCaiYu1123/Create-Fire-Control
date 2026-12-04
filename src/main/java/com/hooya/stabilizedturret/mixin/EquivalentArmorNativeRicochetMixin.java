package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.armor.EquivalentArmor;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;
import rbasamoyai.createbigcannons.block_armor_properties.BlockArmorPropertiesHandler;
import rbasamoyai.createbigcannons.munitions.AbstractCannonProjectile;
import rbasamoyai.createbigcannons.munitions.ProjectileContext;
import rbasamoyai.createbigcannons.munitions.config.components.BallisticPropertiesComponent;

@Pseudo
@Mixin(targets = {
        "rbasamoyai.createbigcannons.munitions.big_cannon.AbstractBigCannonProjectile",
        "riftyboi.cbcmodernwarfare.munitions.medium_cannon.AbstractMediumcannonProjectile"
}, remap = false)
public abstract class EquivalentArmorNativeRicochetMixin {
    // The solver also uses its original hardness penalty for penetration and shell damage.
    @WrapOperation(method = "calculateBlockPenetration",
            at = @At(value = "INVOKE", target = "Ljava/lang/Math;max(DD)D"),
            slice = @Slice(
                    from = @At(value = "INVOKE", target = "Lrbasamoyai/createbigcannons/munitions/config/components/BallisticPropertiesComponent;penetration()F"),
                    to = @At(value = "INVOKE", target = "Lrbasamoyai/createbigcannons/munitions/config/components/BallisticPropertiesComponent;deflection()F")),
            require = 1)
    private double fireControl$surfaceBounceBonus(double bonus, double minimum, Operation<Double> original,
            ProjectileContext context, BlockState state, BlockHitResult hit, @Local BallisticPropertiesComponent ballistics) {
        var level = ((AbstractCannonProjectile) (Object) this).level();
        var pos = hit.getBlockPos();
        if (EquivalentArmor.activeAt(level, pos)) {
            double hardness = EquivalentArmor.ricochetMaterial(
                    () -> BlockArmorPropertiesHandler.getProperties(state).hardness(level, state, pos, true));
            bonus = 1.0 - (hardness - ballistics.penetration());
        }
        return original.call(bonus, minimum);
    }
}
