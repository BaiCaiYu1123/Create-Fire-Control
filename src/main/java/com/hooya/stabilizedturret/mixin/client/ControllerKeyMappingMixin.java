package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.remote.WirelessControllerClient;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(KeyMapping.class)
public abstract class ControllerKeyMappingMixin {
    @Shadow private int clickCount;
    @Shadow boolean isDown;
    @Shadow public abstract InputConstants.Key getKey();

    @Inject(method = "click", at = @At("HEAD"), cancellable = true)
    private static void fireControl$blockMappedClick(InputConstants.Key key, CallbackInfo ci) {
        if (WirelessControllerClient.blocks(key)) ci.cancel();
    }

    @Inject(method = "setDown", at = @At("HEAD"), cancellable = true)
    private void fireControl$blockMappedPress(boolean down, CallbackInfo ci) {
        if (down && WirelessControllerClient.blocks(getKey())) {
            isDown = false;
            ci.cancel();
        }
    }

    @Inject(method = "consumeClick", at = @At("HEAD"), cancellable = true)
    private void fireControl$clearCapturedMapping(CallbackInfoReturnable<Boolean> cir) {
        if (WirelessControllerClient.blocks(getKey())) {
            clickCount = 0;
            // ToggleKeyMapping can ignore setDown(false) while toggle mode is enabled.
            isDown = false;
            cir.setReturnValue(false);
        }
    }
}
