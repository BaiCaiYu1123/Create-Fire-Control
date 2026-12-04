package com.hooya.stabilizedturret.mixin.bearing.custom;

import com.simibubi.create.content.kinetics.RotationPropagator;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = RotationPropagator.class, remap = false)
public interface RotationPropagatorAccessor {
    @Invoker("getAxisModifier")
    static float createFireControl$getAxisModifier(KineticBlockEntity source, Direction face) {
        throw new AssertionError();
    }
}
