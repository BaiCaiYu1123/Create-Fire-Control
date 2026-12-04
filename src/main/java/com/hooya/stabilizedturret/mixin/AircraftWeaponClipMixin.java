package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.controller.AircraftCarrierCollision;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClipContext.class)
public abstract class AircraftWeaponClipMixin {
    @Shadow @Final private ClipContext.Block block;
    @Shadow @Final private CollisionContext collisionContext;

    @Inject(method = "getBlockShape", at = @At("HEAD"), cancellable = true)
    private void createFireControl$clipThroughLaunchCarrier(BlockState state, BlockGetter getter, BlockPos pos,
                                                           CallbackInfoReturnable<VoxelShape> cir) {
        if (block == ClipContext.Block.COLLIDER && collisionContext instanceof EntityCollisionContext context
                && context.getEntity() instanceof Projectile projectile
                && AircraftCarrierCollision.ignoresBlock(projectile, pos)) {
            cir.setReturnValue(Shapes.empty());
        }
    }
}
