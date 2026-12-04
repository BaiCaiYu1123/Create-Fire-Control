package com.hooya.stabilizedturret.mixin.bearing.custom;

import com.hooya.stabilizedturret.content.bearing.custom.client.CustomBearingClient;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(GameRenderer.class)
public abstract class CustomBearingPickMixin {
    @Inject(method = "pick(F)V", at = @At("RETURN"))
    private void cfc$pickBearing(float tick, CallbackInfo info) {
        CustomBearingClient.pick(Minecraft.getInstance(), tick);
    }

    @ModifyArgs(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V"))
    private void cfc$renderFromEditor(Args args) {
        var camera = CustomBearingClient.editorCamera();
        if (camera == null) return;
        args.set(1, camera);
        args.set(2, false);
        args.set(3, false);
    }

    @Inject(method = {"bobView", "bobHurt"}, at = @At("HEAD"), cancellable = true)
    private void cfc$steadyEditorView(PoseStack pose, float tick, CallbackInfo info) {
        if (CustomBearingClient.editorCamera() != null) info.cancel();
    }
}
