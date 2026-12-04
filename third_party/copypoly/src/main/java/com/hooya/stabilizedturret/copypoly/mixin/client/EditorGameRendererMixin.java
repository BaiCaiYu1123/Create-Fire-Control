// SPDX-License-Identifier: MIT

package com.hooya.stabilizedturret.copypoly.mixin.client;

import com.hooya.stabilizedturret.copypoly.client.PolyWorldEditor;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(GameRenderer.class)
public abstract class EditorGameRendererMixin {
    @ModifyArgs(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V"))
    private void fireControl$useEditorCamera(Args args) {
        Entity camera = PolyWorldEditor.editorCamera();
        if (camera == null) return;

        args.set(1, camera);
        args.set(2, false);
        args.set(3, false);
    }

    @Inject(method = {"bobHurt", "bobView"}, at = @At("HEAD"), cancellable = true)
    private void fireControl$keepEditorCameraSteady(PoseStack pose, float partialTick, CallbackInfo ci) {
        if (PolyWorldEditor.editorCamera() != null) ci.cancel();
    }
}
