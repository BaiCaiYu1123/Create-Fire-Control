package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.bearing.BearingStabilizer;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearings;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.simulated_team.simulated.content.blocks.merging_glue.MergingGlueBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps the child plot of a fire-control bearing or a custom bearing during
 * Simulated merging glue. Let it Walk! can supply the mass values before
 * these comparisons are adjusted.
 */
@Mixin(value = MergingGlueBlockEntity.class, remap = false)
public abstract class SimulatedMergingGlueSafetyMixin {
    private static final double CREATE_FIRE_CONTROL$PREFERRED_MASS = Double.MAX_VALUE / 4.0;

    /** First comparison operand is the partner glue's containing body. */
    @ModifyExpressionValue(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ryanhcode/sable/api/physics/mass/MassData;getMass()D",
                    ordinal = 0
            )
    )
    private double createFireControl$preferBoundPartner(double mass) {
        MergingGlueBlockEntity current = (MergingGlueBlockEntity) (Object) this;
        MergingGlueBlockEntity partner = current.getPartnerGlue();
        // When both sides have attachments, keep the controller side deterministically.
        return createFireControl$shouldPreserve(partner, current) && !createFireControl$shouldPreserve(current, partner)
                ? Math.max(mass, CREATE_FIRE_CONTROL$PREFERRED_MASS)
                : mass;
    }

    /** Second comparison operand is the controller glue's containing body. */
    @ModifyExpressionValue(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ryanhcode/sable/api/physics/mass/MassData;getMass()D",
                    ordinal = 1
            )
    )
    private double createFireControl$preferBoundController(double mass) {
        MergingGlueBlockEntity current = (MergingGlueBlockEntity) (Object) this;
        return createFireControl$shouldPreserve(current, current.getPartnerGlue())
                ? Math.max(mass, CREATE_FIRE_CONTROL$PREFERRED_MASS)
                : mass;
    }

    private static boolean createFireControl$shouldPreserve(MergingGlueBlockEntity glue, MergingGlueBlockEntity partner) {
        if (glue == null) return false;
        if (!(Sable.HELPER.getContaining(glue) instanceof ServerSubLevel body)) return false;
        if (BearingStabilizer.isBoundChild(body)) return true;
        SubLevel otherBody = partner == null ? null : Sable.HELPER.getContaining(partner);
        return CustomBearings.hasPhysicalAssembly(body, otherBody);
    }
}
