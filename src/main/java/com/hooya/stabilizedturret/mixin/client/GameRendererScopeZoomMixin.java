package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.ClientAimState;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalDoubleRef;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(GameRenderer.class)
public abstract class GameRendererScopeZoomMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow public abstract boolean isPanoramicMode();

    @WrapMethod(method = "getFov")
    private double stabilizedTurret$applyScopeMagnification(
            Camera camera,
            float partialTick,
            boolean useFovSetting,
            Operation<Double> original,
            @Share("opticalFov") LocalDoubleRef opticalFov
    ) {
        double resolvedFov = original.call(camera, partialTick, useFovSetting);
        if (!useFovSetting || isPanoramicMode() || !ClientAimState.isOpticalView()) {
            return resolvedFov;
        }
        // A cancellable return callback can replace the FOV inside getFov. Use the optical FOV
        // captured before those callbacks, or the player's setting if a camera bypassed that path.
        double capturedFov = opticalFov.get();
        return capturedFov > 0.0 ? capturedFov : stabilizedTurret$magnify(minecraft.options.fov().get());
    }

    @WrapOperation(method = "getFov", at = @At(value = "INVOKE", target =
            "Lnet/neoforged/neoforge/client/ClientHooks;getFieldOfView(Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/Camera;DDZ)D"),
            require = 0)
    private double stabilizedTurret$captureOpticalFov(
            GameRenderer renderer,
            Camera camera,
            double partialTick,
            double baseFov,
            boolean useFovSetting,
            Operation<Double> original,
            @Share("opticalFov") LocalDoubleRef opticalFov
    ) {
        double externalFov = original.call(renderer, camera, partialTick, baseFov, useFovSetting);
        if (!useFovSetting || !ClientAimState.isOpticalView()) {
            return externalFov;
        }
        double magnifiedFov = stabilizedTurret$magnify(baseFov);
        opticalFov.set(magnifiedFov);
        return magnifiedFov;
    }

    @Unique
    private static double stabilizedTurret$magnify(double baseFov) {
        return Math.toDegrees(2.0 * Math.atan(
                Math.tan(Math.toRadians(baseFov) * 0.5) / ClientAimState.getScopeZoom()
        ));
    }
}
