package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.controller.ManagedCannonDamage;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerLevel.class)
public abstract class ManagedCannonTickMixin {
    @WrapOperation(method = "tickNonPassenger", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;tick()V"))
    private void fireControl$tickManagedProjectile(Entity entity, Operation<Void> original) {
        ManagedCannonDamage.tick(entity, () -> original.call(entity));
    }
}
