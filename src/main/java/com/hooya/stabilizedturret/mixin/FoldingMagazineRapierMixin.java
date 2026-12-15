package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineRapierColliders;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.physics.chunk.VoxelNeighborhoodState;
import dev.ryanhcode.sable.physics.impl.rapier.collider.RapierVoxelColliderBakery;
import dev.ryanhcode.sable.physics.impl.rapier.collider.RapierVoxelColliderData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.physics.impl.rapier.RapierPhysicsPipeline", remap = false)
public abstract class FoldingMagazineRapierMixin {
    @Shadow @Final private ServerLevel level;
    @Unique private final FoldingMagazineRapierColliders fireControl$magazineColliders = new FoldingMagazineRapierColliders();
    @Unique private static final String GET_COLLIDER = "Ldev/ryanhcode/sable/physics/impl/rapier/collider/RapierVoxelColliderBakery;"
            + "getPhysicsDataForBlock(Lnet/minecraft/world/level/block/state/BlockState;)"
            + "Ldev/ryanhcode/sable/physics/impl/rapier/collider/RapierVoxelColliderData;";
    @Unique private static final String PACK_VOXEL = "Ldev/ryanhcode/sable/physics/impl/rapier/RapierPhysicsPipeline;"
            + "packBlockState(Ldev/ryanhcode/sable/physics/chunk/VoxelNeighborhoodState;I)I";

    @WrapOperation(method = "handleChunkSectionAddition", at = @At(value = "INVOKE", target = GET_COLLIDER))
    private RapierVoxelColliderData fireControl$uploadMagazine(RapierVoxelColliderBakery bakery, BlockState state,
            Operation<RapierVoxelColliderData> original, @Local(ordinal = 0) BlockPos pos,
            @Share("magazineCollider") LocalBooleanRef magazine) {
        return fireControl$getCollider(bakery, state, original, pos, magazine);
    }

    @WrapOperation(method = "handleBlockChange", at = @At(value = "INVOKE", target = GET_COLLIDER, ordinal = 0))
    private RapierVoxelColliderData fireControl$updateMagazineNeighbor(RapierVoxelColliderBakery bakery, BlockState state,
            Operation<RapierVoxelColliderData> original, @Local(ordinal = 1) BlockPos pos,
            @Share("magazineCollider") LocalBooleanRef magazine) {
        return fireControl$getCollider(bakery, state, original, pos, magazine);
    }

    @WrapOperation(method = "handleBlockChange", at = @At(value = "INVOKE", target = GET_COLLIDER, ordinal = 1))
    private RapierVoxelColliderData fireControl$updateMagazine(RapierVoxelColliderBakery bakery, BlockState state,
            Operation<RapierVoxelColliderData> original, @Local(ordinal = 0) BlockPos pos,
            @Share("magazineCollider") LocalBooleanRef magazine) {
        return fireControl$getCollider(bakery, state, original, pos, magazine);
    }

    @Unique
    private RapierVoxelColliderData fireControl$getCollider(RapierVoxelColliderBakery bakery, BlockState state,
            Operation<RapierVoxelColliderData> original, BlockPos pos, LocalBooleanRef magazine) {
        magazine.set(FoldingMagazineBlock.isMagazine(state) && Sable.HELPER.getContaining(level, pos) != null);
        return magazine.get() ? fireControl$magazineColliders.collider(level, pos, state) : original.call(bakery, state);
    }

    @WrapOperation(method = {"handleChunkSectionAddition", "handleBlockChange"}, at = @At(value = "INVOKE", target = PACK_VOXEL))
    private int fireControl$packMagazine(VoxelNeighborhoodState neighborhood, int collider, Operation<Integer> original,
                                         @Share("magazineCollider") LocalBooleanRef magazine) {
        if (magazine.get()) {
            neighborhood = collider == 0 ? VoxelNeighborhoodState.EMPTY : VoxelNeighborhoodState.CORNER;
        }
        return original.call(neighborhood, collider);
    }

    @Inject(method = "handleBlockChange", at = @At("RETURN"))
    private void fireControl$releaseMagazine(SectionPos section, LevelChunkSection chunk, int x, int y, int z,
                                             BlockState before, BlockState after, CallbackInfo ci) {
        if (FoldingMagazineBlock.isMagazine(before) && !FoldingMagazineBlock.isMagazine(after)) {
            fireControl$magazineColliders.release(new BlockPos(section.minBlockX() + (x & 15),
                    section.minBlockY() + (y & 15), section.minBlockZ() + (z & 15)));
        }
    }

    @Inject(method = "handleChunkSectionRemoval", at = @At("RETURN"))
    private void fireControl$releaseMagazineSection(int x, int y, int z, CallbackInfo ci) {
        fireControl$magazineColliders.releaseSection(x, y, z);
    }
}
