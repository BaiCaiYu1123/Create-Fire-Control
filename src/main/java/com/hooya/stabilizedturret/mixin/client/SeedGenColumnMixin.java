package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.compat.SeedGenColumns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = {"mobius.voxyseedgen.voxy.LadderWriter", "mobius.voxyseedgen.voxy.VoxyChunkWriter"}, remap = false)
public abstract class SeedGenColumnMixin {
    @Inject(method = "column(IIILmobius/voxyseedgen/terrain/ColumnSpans;)V", at = @At("HEAD"), require = 0)
    private void createFireControl$column(int x, int z, int stride, @Coerce Object spans, CallbackInfo ci) {
        SeedGenColumns.capture(this, x, z, stride, spans);
    }
}
