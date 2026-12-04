package com.hooya.stabilizedturret.mixin;

import com.cbc_terminal_ballistics.ballistics.TBImpactService;
import com.cbc_terminal_ballistics.data.MaterialManager;
import com.cbc_terminal_ballistics.util.CBCReflect;
import com.hooya.stabilizedturret.content.armor.ArmorRicochet;
import com.hooya.stabilizedturret.content.armor.EquivalentArmor;
import com.hooya.stabilizedturret.content.armor.PolyArmorImpacts;
import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(targets = "com.cbc_terminal_ballistics.ballistics.TBImpactService", remap = false)
public abstract class PolyArmorTerminalLegacyRicochetMixin {
    // Only the reads in the ricochet formula use the surface material.
    @Definition(id = "toughness", local = @Local(type = double.class, name = "armorToughness"))
    @Expression("toughness")
    @ModifyExpressionValue(method = "calculate", at = @At("MIXINEXTRAS:EXPRESSION"),
            slice = @Slice(
                    from = @At(value = "FIELD", target = "Lcom/cbc_terminal_ballistics/config/TBConfig;RICOCHET_TOUGHNESS_SCALE:Lnet/neoforged/neoforge/common/ModConfigSpec$DoubleValue;"),
                    to = @At(value = "FIELD", target = "Lcom/cbc_terminal_ballistics/config/TBConfig;RICOCHET_VELOCITY_BASELINE:Lnet/neoforged/neoforge/common/ModConfigSpec$DoubleValue;")),
            require = 2, allow = 2)
    private static double fireControl$surfaceBounceToughness(double toughness, Entity projectile, Object context,
            BlockState state, BlockHitResult hit, boolean autocannon,
            @Local(name = "materialState") BlockState materialState, @Local(name = "savedDamage") double savedDamage,
            @Share("ricochetToughness") LocalRef<Double> cachedToughness) {
        var level = projectile.level();
        var pos = hit.getBlockPos();
        if (!EquivalentArmor.activeAt(level, pos)) return toughness;
        var cached = cachedToughness.get();
        if (cached != null) return cached;
        double base = EquivalentArmor.ricochetMaterial(() -> CBCReflect.armorToughness(
                level, state, pos, Math.max(0, state.getBlock().getExplosionResistance())));
        double result = base;
        if (savedDamage > 0 && !PolyArmorImpacts.activeAt(level, pos)) {
            var material = MaterialManager.INSTANCE.get(materialState, base);
            result = TBImpactService.degradedToughness(base, savedDamage,
                    TBImpactService.integrityThreshold(materialState, material, base));
        }
        cachedToughness.set(result);
        return result;
    }

    @Definition(id = "penalty", local = @Local(type = double.class, name = "hardnessPenaltyRaw"))
    @Expression("penalty")
    @ModifyExpressionValue(method = "calculate", at = @At("MIXINEXTRAS:EXPRESSION"),
            slice = @Slice(
                    from = @At(value = "FIELD", target = "Lcom/cbc_terminal_ballistics/config/TBConfig;RICOCHET_VELOCITY_BASELINE:Lnet/neoforged/neoforge/common/ModConfigSpec$DoubleValue;"),
                    to = @At(value = "INVOKE", target = "Lcom/cbc_terminal_ballistics/util/CBCReflect;projectilesCanBounce()Z")),
            require = 1, allow = 1)
    private static double fireControl$surfaceBounceHardnessPenalty(double penalty, Entity projectile, Object context,
            BlockState state, BlockHitResult hit, boolean autocannon, @Local(name = "penetration") double penetration) {
        var level = projectile.level();
        var pos = hit.getBlockPos();
        if (!EquivalentArmor.activeAt(level, pos)) return penalty;
        return EquivalentArmor.ricochetMaterial(() -> CBCReflect.armorHardness(level, state, pos, 1.0)) - penetration;
    }

    @WrapOperation(method = "calculate", at = @At(value = "INVOKE",
            target = "Lcom/cbc_terminal_ballistics/ballistics/TBImpactService;syncImpactOutcome(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Ljava/lang/String;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;ZLnet/minecraft/core/BlockPos;)V"))
    private static void fireControl$syncRicochetDeparture(ServerLevel level, Entity projectile, String outcome,
            Vec3 position, Vec3 velocity, boolean inGround, BlockPos pos, Operation<Void> original,
            Entity shot, Object context, BlockState state, BlockHitResult hit, boolean autocannon) {
        if (outcome.equals("BOUNCE") && PolyArmorImpacts.activeAt(level, pos)) {
            position = ArmorRicochet.departure(level, hit);
        }
        original.call(level, projectile, outcome, position, velocity, inGround, pos);
    }
}
