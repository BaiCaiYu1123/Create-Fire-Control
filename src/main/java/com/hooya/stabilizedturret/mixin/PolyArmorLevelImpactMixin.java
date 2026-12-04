package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.copypoly.PolyBlock;
import com.hooya.stabilizedturret.content.armor.PolyArmorImpacts;
import com.hooya.stabilizedturret.content.controller.ManagedCannonDamage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Addon impact implementations may remove their block directly instead of queuing damage. */
@Mixin(Level.class)
public abstract class PolyArmorLevelImpactMixin {
    @Inject(method="setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",at=@At("HEAD"),cancellable=true)
    private void fireControl$keepImpactedSolid(BlockPos pos,BlockState state,int flags,int depth,CallbackInfoReturnable<Boolean> cir){
        var level=(Level)(Object)this;
        if (ManagedCannonDamage.blocksTerrain()) {
            cir.setReturnValue(false);
            return;
        }
        if(state.isAir()&&PolyArmorImpacts.activeAt(level,pos)&&level.getBlockState(pos).getBlock() instanceof PolyBlock)cir.setReturnValue(false);
    }

    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void fireControl$protectDestroyedBlocks(BlockPos pos, boolean drop, Entity source, int depth,
                                                   CallbackInfoReturnable<Boolean> cir) {
        if (ManagedCannonDamage.blocksTerrain()) cir.setReturnValue(false);
    }

    @Inject(method = "removeBlockEntity", at = @At("HEAD"), cancellable = true)
    private void fireControl$protectBlockEntities(BlockPos pos, CallbackInfo ci) {
        if (ManagedCannonDamage.blocksTerrain()) ci.cancel();
    }
}
