package com.hooya.stabilizedturret.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.hooya.stabilizedturret.client.MathematicalMissileVisuals;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.hooya.stabilizedturret.client.MissileLongRangeEffects;
import com.hooya.stabilizedturret.client.renderer.Df26BallisticMissileEntityVisualRenderer;
import com.hooya.stabilizedturret.content.controller.MianbaoAirDefenseCompat;
import com.hooya.stabilizedturret.content.controller.MianbaoCountermeasureCompat;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Narrow distance override for supported Mianbao missiles. */
@Mixin(value = EntityRenderDispatcher.class, priority = 2000)
public abstract class EntityRenderDispatcherMixin {
    @WrapOperation(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/entity/EntityRenderer;render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private void createFireControl$renderFlightAttitude(EntityRenderer<?> renderer, Entity model, float yaw,
                                                            float partial, PoseStack poses, MultiBufferSource buffers,
                                                            int packedLight, Operation<Void> render) {
        Vec3 movement = model.getDeltaMovement();
        Vec3 poseMotion = MathematicalMissileVisuals.rendererMotion(model, partial, movement);
        if (poseMotion == movement) {
            render.call(renderer, model, yaw, partial, poses, buffers, packedLight);
            return;
        }
        model.setDeltaMovement(poseMotion);
        try {
            render.call(renderer, model, yaw, partial, poses, buffers, packedLight);
        } finally {
            model.setDeltaMovement(movement);
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void stabilizedTurret$trackMissileRender(
            E entity,
            double x,
            double y,
            double z,
            float yaw,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int packedLight,
            CallbackInfo ci
    ) {
        if (com.hooya.stabilizedturret.client.VirtualScopeVisibility.hides(entity)
                || com.hooya.stabilizedturret.client.ClientWeaponViewState.suppressDuplicate(entity)
                || MissileLongRangeEffects.shouldSuppressDuplicateAirMissile(entity)
                || MissileLongRangeEffects.shouldSuppressNativeMissile(entity)) {
            ci.cancel();
            return;
        }
        MissileLongRangeEffects.onMissileRendered(entity);
        if (MissileLongRangeEffects.isDf26Visual(entity)
                && Df26BallisticMissileEntityVisualRenderer.render(
                entity, x, y, z, poseStack, buffers, packedLight)) {
            ci.cancel();
        }
    }

    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void stabilizedTurret$forceSupportedMissileVisibility(
            E entity,
            Frustum frustum,
            double cameraX,
            double cameraY,
            double cameraZ,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (!MianbaoAirDefenseCompat.isAnyFireControlMissile(entity)
                && !MianbaoCountermeasureCompat.isCountermeasure(entity)) {
            return;
        }

        // Only these exact ATGM entity types bypass distance/frustum culling.
        // Their lifetime is capped server-side, so render work cannot
        // accumulate permanently.
        cir.setReturnValue(true);
    }
}
