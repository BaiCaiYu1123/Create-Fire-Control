package com.hooya.stabilizedturret.mixin.bearing.custom;

import com.hooya.stabilizedturret.content.bearing.custom.CustomBearings;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper.AssemblyTransform;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SubLevelAssemblyHelper.class, remap = false)
public abstract class CustomBearingAssemblyMixin {
    @Inject(method = "moveBlocks", at = @At("RETURN"))
    private static void cfc$moveBearingWithSupport(ServerLevel level, AssemblyTransform transform,
                                                   Iterable<BlockPos> blocks, CallbackInfo info) {
        CustomBearings.moveMounts(level, transform, blocks);
    }
}
