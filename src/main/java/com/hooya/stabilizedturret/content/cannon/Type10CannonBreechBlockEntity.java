package com.hooya.stabilizedturret.content.cannon;

import com.hooya.stabilizedturret.registry.ModCbcContent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public final class Type10CannonBreechBlockEntity extends RecoilingBreechBlockEntity {
    public Type10CannonBreechBlockEntity(BlockPos pos, BlockState state) {
        super(ModCbcContent.TYPE_10_CANNON_BREECH_BLOCK_ENTITY.get(), pos, state);
    }
}
