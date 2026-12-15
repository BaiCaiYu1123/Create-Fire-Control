package com.hooya.stabilizedturret.mixin.bearing.custom;

import com.google.common.collect.Iterables;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingConnections;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(value = LevelPlot.class, remap = false)
public abstract class CustomBearingPlotConnectionsMixin {
    @Shadow public abstract SubLevel getSubLevel();

    @Unique private List<BlockEntitySubLevelActor> cfc$bearingActors;

    @Inject(method = "getBlockEntityActors", at = @At("RETURN"), cancellable = true)
    private void cfc$includeBearingConnections(CallbackInfoReturnable<Iterable<BlockEntitySubLevelActor>> info) {
        var body = getSubLevel();
        if (!CustomBearingConnections.hasConnections(body)) return;
        if (cfc$bearingActors == null) cfc$bearingActors = List.of(CustomBearingConnections.createPlotActor(body));
        info.setReturnValue(Iterables.concat(info.getReturnValue(), cfc$bearingActors));
    }
}
