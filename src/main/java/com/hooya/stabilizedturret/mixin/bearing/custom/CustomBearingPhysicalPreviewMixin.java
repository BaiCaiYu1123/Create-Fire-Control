package com.hooya.stabilizedturret.mixin.bearing.custom;

import com.hooya.stabilizedturret.content.bearing.custom.client.CustomBearingClient;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ClientSubLevel.class, remap = false)
public abstract class CustomBearingPhysicalPreviewMixin {
    @Inject(method = "renderPose()Ldev/ryanhcode/sable/companion/math/Pose3dc;", at = @At("HEAD"), cancellable = true)
    private void cfc$previewCurrentPose(CallbackInfoReturnable<Pose3dc> result) {
        cfc$previewInterpolatedPose(Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true), result);
    }

    @Inject(method = "renderPose(F)Ldev/ryanhcode/sable/companion/math/Pose3dc;", at = @At("HEAD"), cancellable = true)
    private void cfc$previewInterpolatedPose(float tick, CallbackInfoReturnable<Pose3dc> result) {
        var preview = CustomBearingClient.physicalPreview((ClientSubLevel) (Object) this, tick);
        if (preview != null) result.setReturnValue(preview);
    }
}
